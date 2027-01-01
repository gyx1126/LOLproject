package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrameThroughputIT {
    @Test void realFrames() throws Exception {
        var files = new ReplayFiles(System.getenv("REPLAY_BENCH_DIR"));
        var videos = Arrays.stream(System.getenv("REPLAY_BENCH_IDS").split(",")).map(UUID::fromString).toList();
        assertEquals(3, videos.size());
        int n = Integer.parseInt(System.getenv("REPLAY_BENCH_WORKERS"));
        assertTrue(n == 1 || n == 2);
        try (var pool = MysqlQueue.pool(); var second = MysqlQueue.pool()) {
            try (var c = pool.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT DATABASE(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
                assertTrue(r.next() && r.getString(1).endsWith("_test"));
                assertEquals(0, r.getLong(2));
            }
            MysqlQueue.initialize(pool);
            boolean broker = Boolean.getBoolean("rabbit");
            var settings = new RabbitSettings(broker, Integer.getInteger("rabbitPort", 5672),
                    "bench." + UUID.randomUUID(), n, Integer.getInteger("prefetch", 1));
            var store = new MysqlFrameJobStore(pool, broker);
            var workers = new ArrayList<FrameJobs>();
            var counts = new ArrayList<AtomicInteger>();
            for (int i = 0; i < (broker ? 1 : n); i++) {
                var counter = new AtomicInteger();
                counts.add(counter);
                var decoder = new FfmpegFrameExtractor("", settings) {
                    @Override public byte[] extractQueued(java.nio.file.Path path, long at) throws java.io.IOException {
                        counter.incrementAndGet();
                        return super.extractQueued(path, at);
                    }
                };
                workers.add(new FrameJobs(i == 0 ? store : new MysqlFrameJobStore(second), new VideoFrames(files, decoder), settings));
            }
            var digest = MessageDigest.getInstance("SHA-256");
            long elapsed = 0;
            try {
                workers.forEach(FrameJobs::start);
                for (int batch = 0; batch < 2; batch++) {
                    var ids = new ArrayList<UUID>();
                    long start = System.nanoTime();
                    for (int i = 0; i < 9; i++) {
                        ids.add(workers.getFirst().submit(videos.get(i % 3), 1000 + batch * 6000 + i / 3 * 2000).id());
                    }
                    while (true) {
                        try (var c = pool.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                                "SELECT COUNT(*) FROM frame_jobs WHERE state='SUCCEEDED'")) {
                            assertTrue(r.next());
                            if (r.getInt(1) == (batch + 1) * 9) break;
                        }
                        assertTrue(System.nanoTime() - start < 120_000_000_000L);
                        Thread.sleep(20);
                    }
                    elapsed += System.nanoTime() - start;
                    for (var id : ids) {
                        byte[] png = store.result(id).orElseThrow();
                        assertTrue(png.length > 8 && png[0] == (byte) 137);
                        digest.update(png);
                    }
                }
            } finally { workers.forEach(FrameJobs::stop); }
            assertTrue(counts.stream().allMatch(x -> x.get() > 0));
            assertEquals(18, counts.stream().mapToInt(AtomicInteger::get).sum());
            System.out.printf(Locale.ROOT, "FRAMES workers=%d counts=%s seconds=%.3f fps=%.3f digest=%s%n",
                    n, counts, elapsed / 1e9, 18e9 / elapsed, HexFormat.of().formatHex(digest.digest()));
        }
    }
}
