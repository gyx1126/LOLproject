package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.MysqlQueue.*;

/** Run explicitly against a fresh disposable MySQL schema ending in _test. */
class MysqlFrameJobIT {
    @TempDir Path dir;
    private final UUID replay = UUID.randomUUID();

    @Test void migrationAndCompetingWorkers() throws Exception {
        try (var pool = MysqlQueue.pool(); var other = MysqlQueue.pool()) {
            try (var c = pool.getConnection(); var s = c.createStatement();
                 var r = s.executeQuery("SELECT DATABASE(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
                assertTrue(r.next());
                assertTrue(r.getString(1).endsWith("_test"));
                assertEquals(0, r.getLong(2), "Use an empty test database");
            }
            var a = new MysqlFrameJobStore(pool);
            var b = new MysqlFrameJobStore(other);
            rollbackInvalidImport(pool);
            migrate(pool, a);
            var claim = a.claimNext().orElseThrow();
            assertEquals(3, claim.job().atMs());
            assertTrue(b.claimNext().isEmpty());
            transaction(pool, c -> update(c, "UPDATE frame_jobs SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",
                    claim.job().id()));
            assertFalse(a.complete(claim, new byte[]{1}));
            var replacement = b.claimNext().orElseThrow();
            assertEquals(claim.job().id(), replacement.job().id());
            assertNotEquals(claim.token(), replacement.token());
            a.fail(claim, "过期");
            assertFalse(a.complete(claim, new byte[]{2}));
            assertTrue(b.complete(replacement, new byte[]{3}));
            assertFalse(b.complete(replacement, new byte[]{4}));
            assertArrayEquals(new byte[]{3}, a.result(claim.job().id()).orElseThrow());

            var poison = a.submit(replay, 99, 1).orElseThrow();
            for (int attempt = 1; attempt <= 3; attempt++) {
                var active = b.claimNext().orElseThrow();
                assertEquals(poison.id(), active.job().id());
                b.reject(active, "临时错误", true);
                if (attempt < 3) {
                    assertEquals(1, a.status(1).delayed());
                    assertTrue(a.claimNext().isEmpty());
                    assertTrue(a.submit(replay, 98, 1).isEmpty());
                    transaction(pool, c -> update(c, "UPDATE frame_jobs SET queued_at=0 WHERE id=?", poison.id()));
                }
            }
            assertTrue(a.status(1).deadLetters().stream().anyMatch(d -> d.jobId().equals(poison.id()) && d.attempts() == 3));
            assertEquals(poison.id(), b.submit(replay, 99, 1).orElseThrow().id());
            assertTrue(a.complete(a.claimNext().orElseThrow(), new byte[]{9}));

            var submitted = race(() -> a.submit(replay, 10, 1), () -> b.submit(replay, 10, 1));
            assertEquals(submitted.getFirst().orElseThrow().id(), submitted.getLast().orElseThrow().id());
            assertEquals(1, race(a::claimNext, b::claimNext).stream().filter(Optional::isPresent).count());
            assertTrue(a.submit(replay, 11, 1).isEmpty());
            assertEquals(1, race(() -> a.submit(replay, 12, 2), () -> b.submit(replay, 13, 2))
                    .stream().filter(Optional::isPresent).count());
            a.submit(replay, 14, 3).orElseThrow();
            var two = race(a::claimNext, b::claimNext);
            assertNotEquals(two.getFirst().orElseThrow().job().id(), two.getLast().orElseThrow().job().id());
        }
    }

    private void rollbackInvalidImport(DataSource pool) throws Exception {
        var source = dir.resolve("invalid.sqlite3");
        try (var sqlite = new SqliteFrameJobStore(source.toString())) {
            sqlite.submit(replay, 1, 9).orElseThrow();
            sqlite.submit(replay, 2, 9).orElseThrow();
        }
        // Simulate a damaged legacy row after a valid one.
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + source);
             var s = c.createStatement()) {
            s.execute("PRAGMA ignore_check_constraints=ON");
            s.executeUpdate("UPDATE frame_jobs SET at_ms=-1 WHERE at_ms=2");
        }
        assertThrows(IllegalStateException.class, () -> FrameJobMigration.copy(source, pool));
        try (var c = pool.getConnection(); var s = c.createStatement();
             var r = s.executeQuery("SELECT COUNT(*) FROM frame_jobs")) {
            assertTrue(r.next());
            assertEquals(0, r.getLong(1));
        }
    }

    private void migrate(DataSource pool, MysqlFrameJobStore target) throws Exception {
        var source = dir.resolve("录像 任务.sqlite3");
        UUID done, failed, running;
        UUID reportId;
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var snapshot = ReportStoreTests.sample("武器", "疑似小兵攻击");
        byte[] png = {9, 8, 7};
        try (var sqlite = new SqliteFrameJobStore(source.toString())) {
            new ReplayCatalog(sqlite, new ReplayFiles(dir.toString())).registerLegacy(
                    new ReplayCatalog.Video(replay, "录像.mp4", 100, 1000, 5000, 1920, 1080, "a".repeat(64)));
            done = sqlite.submit(replay, 1, 9).orElseThrow().id();
            sqlite.complete(sqlite.claimNext().orElseThrow(), png);
            failed = sqlite.submit(replay, 2, 9).orElseThrow().id();
            sqlite.fail(sqlite.claimNext().orElseThrow(), "视频不可用");
            running = sqlite.submit(replay, 3, 9).orElseThrow().id();
            sqlite.claimNext().orElseThrow();
            reportId = new ReportStore(sqlite, json).save(replay, snapshot);
            assertThrows(IOException.class, () -> FrameJobMigration.copy(source, pool));
        }
        byte[] original = Files.readAllBytes(source);
        String prior = target.reportGeneration();
        assertEquals(3, FrameJobMigration.copy(source, pool));
        String imported = target.reportGeneration();
        assertNotEquals(prior, imported);
        assertEquals(3, FrameJobMigration.copy(source, pool));
        assertEquals(imported, target.reportGeneration());
        assertArrayEquals(original, Files.readAllBytes(source));
        var reports = new ReportStore(target, json);
        assertEquals(snapshot, reports.find(reportId).orElseThrow().snapshot());
        assertEquals(1, reports.search(new ReportStore.Filter("武器", "剑姬", "疑似小兵攻击", null, null), 1, 5).total());
        var library = new ReplayCatalog(target, new ReplayFiles(dir.toString()));
        var video = library.page(1, 5).items().getFirst();
        assertEquals("录像.mp4", video.name());
        assertEquals(1, video.queued());
        assertEquals(1, video.failed());
        assertEquals(1, video.succeeded());
        assertEquals(3, library.jobs(replay, 1, 2).total());
        assertArrayEquals(png, target.result(done).orElseThrow());
        assertEquals("视频不可用", target.find(failed).orElseThrow().error());
        assertEquals(FrameJob.State.QUEUED, target.find(running).orElseThrow().state());
        assertEquals(failed, target.submit(replay, 2, 9).orElseThrow().id());
        assertThrows(IllegalStateException.class, () -> FrameJobMigration.copy(source, pool));
        assertNull(target.find(failed).orElseThrow().error());
        assertArrayEquals(png, target.result(done).orElseThrow());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + source);
             var s = c.createStatement(); var r = s.executeQuery("SELECT state FROM frame_jobs WHERE at_ms=3")) {
            assertTrue(r.next());
            assertEquals("RUNNING", r.getString(1));
        }
        // Settle the retried row so only the interrupted task remains.
        transaction(pool, c -> update(c, "UPDATE frame_jobs SET state='FAILED' WHERE id=?", failed));
    }

    private static <T> List<T> race(Callable<T> a, Callable<T> b) throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(2);
            var first = executor.submit(() -> { gate.countDown(); gate.await(); return a.call(); });
            var second = executor.submit(() -> { gate.countDown(); gate.await(); return b.call(); });
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
    }
}
