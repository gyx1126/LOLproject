package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.ReportStore.*;

class ReportCacheIT {
    private static final int CLIENTS = 8;
    private static final Filter ALL = new Filter("", "", "", null, null);

    @Test void compareAndVerify() throws Exception {
        int port = Integer.parseInt(System.getenv("REPLAY_REDIS_PORT"));
        var json = new ObjectMapper();
        try (var pool = MysqlQueue.pool()) {
            try (var c = pool.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT DATABASE(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
                assertTrue(r.next() && r.getString(1).endsWith("_test"));
                assertEquals(0, r.getLong(2));
            }
            MysqlQueue.initialize(pool);
            try (var c = pool.getConnection()) { ReportQueryIT.seed(c); }
            var db = new MysqlFrameJobStore(pool);
            var store = new ReportStore(db, json);
            try (var direct = new ReportReader(store, db, json, false, port, "");
                 var a = new ReportReader(store, db, json, true, port, "");
                 var b = new ReportReader(store, db, json, true, port, "");
                 var offline = new ReportReader(store, db, json, true, 1, "")) {
                assertEquals(direct.search(ALL, 1, 5), offline.search(ALL, 1, 5));
                assertTrue(offline.cache.bypassed());
                var missing = UUID.randomUUID();
                assertTrue(a.find(missing).isEmpty());
                assertTrue(b.find(missing).isEmpty());
                assertEquals(1, b.cache.hits.sum());
                var filter = new Filter("测试", "", "", null, null);
                assertEquals(0, a.search(filter, 1, 5).total());
                assertEquals(0, b.search(filter, 1, 5).total());
                assertEquals(2, b.cache.hits.sum());
                var old = db.reportGeneration();
                assertThrows(IllegalArgumentException.class, () -> db.catalog(true, c -> {
                    ReportSchema.invalidate(c);
                    throw new IllegalArgumentException();
                }));
                assertEquals(old, db.reportGeneration());
                var id = store.save(UUID.randomUUID(), ReportStoreTests.sample("测试", "未知"));
                assertNotEquals(old, db.reportGeneration());
                // Simulate an old miss completing after commit.
                a.cache.read(old, List.of("page", ALL, 1, 5), Page.class, () -> new Page(0, List.of()));
                assertEquals(1, b.search(filter, 1, 5).total());
                assertEquals(store.find(id), a.find(id));
                assertEquals(store.find(id), b.find(id));
                long before = a.cache.loads.sum() + b.cache.loads.sum();
                try (var workers = Executors.newFixedThreadPool(CLIENTS)) {
                    var gate = new CyclicBarrier(CLIENTS);
                    List<Future<Page>> tasks = new ArrayList<>();
                    for (int i = 0; i < CLIENTS; i++) {
                        var reader = i % 2 == 0 ? a : b;
                        tasks.add(workers.submit(() -> { gate.await(); return reader.search(ALL, 1, 5); }));
                    }
                    var expected = direct.search(ALL, 1, 5);
                    assertEquals(30001, expected.total());
                    for (var task : tasks) assertEquals(expected, task.get());
                }
                assertEquals(1, a.cache.loads.sum() + b.cache.loads.sum() - before);
                assertEquals(direct.search(ALL, 2, 3), a.search(ALL, 2, 3));
                for (int i = 0; i < 16; i++) assertEquals(direct.search(query(i), 1, 5), a.search(query(i), 1, 5));
                for (String workload : List.of("hot", "mixed", "unique")) {
                    measure(direct, workload);
                    measure(a, workload);
                }
            }
        }
    }

    private Filter query(int i) {
        return new Filter("H" + i % 100, "", "", (long) (i / 100), null);
    }

    private void measure(ReportReader reader, String workload) throws Exception {
        int n = workload.equals("unique") ? 240 : 800;
        long[] times = new long[n];
        long hits = reader.cache == null ? 0 : reader.cache.hits.sum();
        long elapsed;
        try (var pool = Executors.newFixedThreadPool(CLIENTS)) {
            var ready = new CountDownLatch(CLIENTS);
            var start = new CountDownLatch(1);
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < CLIENTS; i++) {
                int first = i;
                tasks.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int k = first; k < n; k += CLIENTS) {
                        var filter = query(switch (workload) {
                            case "unique" -> k + 100;
                            case "mixed" -> k % 5 == 0 ? 1000 + k : k % 16;
                            default -> k % 16;
                        });
                        long t = System.nanoTime();
                        var page = reader.search(filter, 1, 5);
                        times[k] = System.nanoTime() - t;
                        assertEquals(5, page.items().size());
                    }
                    return null;
                }));
            }
            ready.await();
            long begin = System.nanoTime();
            start.countDown();
            for (var task : tasks) task.get();
            elapsed = System.nanoTime() - begin;
        }
        Arrays.sort(times);
        if (reader.cache != null) {
            hits = reader.cache.hits.sum() - hits;
            assertEquals(switch (workload) {
                case "unique" -> 0;
                case "mixed" -> n * 4 / 5;
                default -> n;
            }, hits);
        }
        System.out.printf(Locale.ROOT, "CACHE workload=%s redis=%s median=%.3f p95=%.3f qps=%.1f hits=%d/%d%n",
                workload, reader.cache != null, times[n/2]/1e6, times[n*95/100-1]/1e6, n*1e9/elapsed, hits, n);
    }
}
