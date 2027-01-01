package local.lolproject.replay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in Windows drill. Only children created here are eligible for termination. */
class WorkerRecoveryIT {
    private final String queue = "drill." + UUID.randomUUID();
    private final Path dir = Path.of("target", queue);
    private final List<Process> workers = new ArrayList<>();

    private Process start(String name) throws Exception {
        var p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Xmx256m", "-cp", System.getProperty("surefire.test.class.path"), DrillWorker.class.getName(),
                System.getProperty("rabbitPort", "5672"), queue)
                .redirectErrorStream(true).redirectOutput(dir.resolve(name + ".log").toFile()).start();
        workers.add(p);
        new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "$p=Get-Process -Id " + p.pid() + "; while(!$p.HasExited) { $p.Refresh(); "
                        + "$p.PeakWorkingSet64; Start-Sleep -Milliseconds 500 }")
                .redirectOutput(dir.resolve(name + ".rss").toFile()).start();
        System.out.println("WORKER " + name + " pid=" + p.pid());
        return p;
    }

    private static long scalar(Connection c, String sql) throws Exception {
        try (var s = c.createStatement(); var r = s.executeQuery(sql)) {
            assertTrue(r.next());
            return r.getLong(1);
        }
    }

    @Test void recoverWhileSaturated() throws Exception {
        Files.createDirectories(dir);
        var videos = Arrays.stream(System.getenv("REPLAY_BENCH_IDS").split(",")).map(UUID::fromString).toList();
        assertEquals(3, videos.size());
        try (var pool = MysqlQueue.pool(); var c = pool.getConnection()) {
            assertTrue(c.getCatalog().endsWith("_test"));
            assertEquals(0, scalar(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()"));
            MysqlQueue.initialize(pool);
            try (var s = c.createStatement()) {
                s.execute("CREATE TABLE saved(id CHAR(36), stamp BIGINT)");
                s.execute("""
                        CREATE TRIGGER audit_save AFTER UPDATE ON frame_jobs FOR EACH ROW
                        BEGIN IF NEW.state='SUCCEEDED' THEN
                        INSERT INTO saved VALUES(NEW.id, ROUND(UNIX_TIMESTAMP(NOW(3))*1000));
                        END IF; END""");
            }
            var store = new MysqlFrameJobStore(pool, true);
            var a = start("A");
            var b = start("B");
            var accepted = new HashMap<Long, UUID>();
            long begin = System.currentTimeMillis(), killed = 0, restarted = 0, last = 0;
            long blocked = 0, peak = 0, peakQueued = 0, filled = 0;
            int total = 360;
            while (true) {
                long now = System.currentTimeMillis();
                assertTrue(now - begin < 420000, "drill timeout");
                assertTrue(b.isAlive());
                if (killed == 0) {
                    assertTrue(a.isAlive());
                    if (now - begin > 30000 && a.children().anyMatch(child -> child.info().command()
                            .orElse("").toLowerCase(Locale.ROOT).endsWith("ffmpeg.exe")
                            && child.info().startInstant().map(t -> now - t.toEpochMilli() < 150).orElse(false))) {
                        killed = now;
                        a.destroyForcibly();
                        assertTrue(a.waitFor(5, TimeUnit.SECONDS));
                        System.out.println("KILL " + killed);
                    }
                } else if (restarted == 0 && now - killed >= 20000) {
                    start("C");
                    restarted = now;
                }
                while (accepted.size() < total) {
                    int i = accepted.size();
                    long ms = 1000 + 35L * i;
                    var job = store.submit(videos.get(i % 3), ms, 9);
                    if (job.isEmpty()) {
                        blocked++;
                        break;
                    }
                    accepted.put(ms, job.get().id());
                }
                if (accepted.size() == total && filled == 0) filled = System.currentTimeMillis();
                peakQueued = Math.max(peakQueued, scalar(c, "SELECT COUNT(*) FROM frame_jobs WHERE state='QUEUED'"));
                long done = scalar(c, "SELECT COUNT(*) FROM saved");
                peak = Math.max(peak, accepted.size() - done);
                if (now - last >= 10000 || done == total) {
                    System.out.printf("PROGRESS ms=%d accepted=%d saved=%d%n", now - begin, accepted.size(), done);
                    last = now;
                }
                if (done >= total) break;
                Thread.sleep(100);
            }
            long elapsed = System.currentTimeMillis() - begin;
            assertTrue(killed > 0 && restarted > killed && blocked > 0);
            assertEquals(9, peak);
            assertEquals(total, scalar(c, "SELECT COUNT(*) FROM frame_jobs"));
            assertEquals(total, scalar(c, "SELECT COUNT(DISTINCT id) FROM saved"));
            assertEquals(total, scalar(c, "SELECT COUNT(*) FROM saved"));
            assertEquals(0, scalar(c, "SELECT COUNT(*) FROM frame_outbox"));
            long solo = scalar(c, "SELECT COUNT(*) FROM saved WHERE stamp BETWEEN " + killed + " AND " + restarted);
            assertTrue(solo > 0);
            System.out.printf(Locale.ROOT, "TOTAL ms=%d fps=%.3f peak=%d full=%d solo=%d%n",
                    elapsed, total * 1000.0 / elapsed, peak, blocked, solo);
            System.out.printf("BACKLOG queued=%d drainMs=%d%n", peakQueued, begin + elapsed - filled);
            assertTrue(peakQueued > 0);
            verify(c, accepted, killed);
        } finally {
            for (Process p : workers) if (p.isAlive()) {
                p.getOutputStream().close();
                if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroyForcibly();
            }
        }
    }

    private void verify(Connection c, Map<Long, UUID> accepted, long killed) throws Exception {
        var begins = new HashMap<Long, List<Long>>();
        var ends = new HashSet<Long>();
        for (String name : List.of("A", "B", "C")) {
            long started = 0;
            boolean activeBeforeCrash = false;
            for (var line : Files.readAllLines(dir.resolve(name + ".log"), java.nio.charset.Charset.defaultCharset())) {
                if (line.startsWith("BEGIN ")) {
                    String[] v = line.split(" ");
                    begins.computeIfAbsent(Long.valueOf(v[1]), key -> new ArrayList<>()).add(Long.valueOf(v[2]));
                    activeBeforeCrash |= Long.parseLong(v[2]) < killed;
                    started++;
                }
                if (line.startsWith("END ")) assertTrue(ends.add(Long.valueOf(line.substring(4))));
            }
            long rss = Files.readAllLines(dir.resolve(name + ".rss")).stream().mapToLong(Long::parseLong).max().orElseThrow();
            System.out.println("STATS " + name + " starts=" + started + " peakMiB=" + rss / 1048576);
            assertTrue(started > 0 && rss > 0);
            assertEquals(!name.equals("C"), activeBeforeCrash);
        }
        assertEquals(accepted.keySet(), begins.keySet());
        assertEquals(accepted.keySet(), ends);
        var waits = new ArrayList<Long>();
        int replays = 0;
        try (var s = c.createStatement(); var r = s.executeQuery("""
                SELECT j.id,at_ms,queued_at,stamp FROM frame_jobs j JOIN saved ON saved.id=j.id
                WHERE state='SUCCEEDED' AND LEFT(png,8)=UNHEX('89504E470D0A1A0A')""")) {
            while (r.next()) {
                long ms = r.getLong(2);
                assertEquals(accepted.get(ms), UUID.fromString(r.getString(1)));
                var times = begins.get(ms);
                Collections.sort(times);
                waits.add(times.getFirst() - r.getLong(3));
                if (times.size() > 1) {
                    assertEquals(2, times.size());
                    assertTrue(times.getFirst() <= killed && times.getLast() > killed);
                    replays++;
                    System.out.printf("RECOVERY at=%d restartMs=%d savedMs=%d%n",
                            ms, times.getLast() - killed, r.getLong(4) - killed);
                }
            }
        }
        assertEquals(1, replays);
        assertEquals(accepted.size(), waits.size());
        Collections.sort(waits);
        for (int p : List.of(50, 95, 99, 100))
            System.out.printf("WAIT p%d=%dms%n", p, waits.get((p * waits.size() + 99) / 100 - 1));
    }
}
