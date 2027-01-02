package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.awaitility.Awaitility.await;

class MatchRunTests {
    @TempDir Path dir;
    private final UUID id = UUID.randomUUID();
    private final TradeAgent.Context context = new TradeAgent.Context("1", "甲", "乙", "");
    private final ObjectMapper mapper = new ObjectMapper();

    static void concurrent(MatchRunStore a, MatchRunStore b) throws Exception {
        var input = new MatchRunStore.Input(UUID.randomUUID(), new TradeAgent.Context("1", "甲", "乙", ""), "补刀");
        var gate = new CyclicBarrier(20);
        var ids = new HashSet<UUID>();
        try (var pool = Executors.newFixedThreadPool(20)) {
            var tasks = new ArrayList<Future<UUID>>();
            for (int i = 0; i < 20; i++) {
                var store = i % 2 == 0 ? a : b;
                tasks.add(pool.submit(() -> {
                    gate.await(10, TimeUnit.SECONDS);
                    return store.submit(input, UUID.randomUUID()).runId();
                }));
            }
            for (var f : tasks) ids.add(f.get(15, TimeUnit.SECONDS));
        }
        assertEquals(1, ids.size());
        var first = ids.iterator().next();
        var lease = a.claim();
        assertEquals(first, lease.run());
        assertEquals("STOPPED", b.stop(input.replayId(), first).state());
        assertThrows(CancellationException.class, () -> a.save(lease, "DONE", null, ""));
        assertFalse(a.renew(lease));
        var second = a.submit(input, UUID.randomUUID());
        assertNotEquals(first, second.runId());
        a.save(a.claim(), "DONE", null, "完成");
        assertEquals("STOPPED", b.find(input.replayId(), first).state());
    }

    @Test void sqliteSerializesTwentySubmitters() throws Exception {
        try (var db = new SqliteFrameJobStore(dir.resolve("runs.db").toString())) {
            concurrent(new MatchRunStore(db, mapper), new MatchRunStore(db, mapper));
        }
    }

    @Test void restartAndLegacyReadback() throws Exception {
        var path = dir.resolve("jobs.db").toString();
        var old = dir.resolve(id + ".match.json");
        var legacy = "{\"replayId\":\"" + id + "\",\"state\":\"DONE\",\"progress\":null,\"message\":\"旧版\"}";
        Files.writeString(old, legacy);
        var files = new ReplayFiles(dir.toString());
        UUID finished = UUID.randomUUID(), abandoned = UUID.randomUUID();
        var input = new MatchRunStore.Input(id, context, "对线");
        try (var db = new SqliteFrameJobStore(path)) {
            var store = new MatchRunStore(db, mapper);
            var service = new MatchReviews(files, null, null, mapper, store);
            assertEquals("旧版", service.status(id).message());
            service.close();
            store.submit(input, finished);
            store.save(store.claim(), "DONE", new MatchScanner.Progress(5, 5, 1, 2, List.of()), "完成");
            store.submit(input, abandoned);
            store.save(store.claim(), "RUNNING", new MatchScanner.Progress(2, 5, 0, 1, List.of()), "");
        }
        try (var db = new SqliteFrameJobStore(path)) {
            var store = new MatchRunStore(db, mapper);
            var service = new MatchReviews(files, null, null, mapper, store);
            assertEquals("QUEUED", service.status(id).state());
            assertEquals(2, service.status(id, abandoned).progress().sampled());
            assertEquals(5, service.status(id, finished).progress().sampled());
            assertEquals("旧版", service.legacy(id).message());
            assertEquals(legacy, Files.readString(old));
            assertThrows(ResponseStatusException.class, () -> service.status(UUID.randomUUID(), finished));
            assertEquals(abandoned, store.submit(input, UUID.randomUUID()).runId());
            service.close();
        }
    }

    @Test void queuedInputsAreIndependent() throws Exception {
        var files = new ReplayFiles(dir.toString());
        Files.createFile(files.path(id));
        var catalog = mock(ReplayCatalog.class);
        when(catalog.durationMs(id)).thenReturn(2000L);
        var scan = mock(MatchScanner.class);
        var gate = new CountDownLatch(1);
        when(scan.scan(eq(id), anyLong(), any(), anyString(), any())).thenAnswer(call -> {
            gate.await(5, TimeUnit.SECONDS);
            return new MatchScanner.Progress(2, 2, 0, 0, List.of());
        });
        try (var db = new SqliteFrameJobStore(dir.resolve("jobs.db").toString())) {
            var service = new MatchReviews(files, catalog, scan, mapper, new MatchRunStore(db, mapper));
            try {
                var first = service.start(id, context, "兵线");
                var second = service.start(id, context, "消耗");
                assertNotEquals(first.runId(), second.runId());
                assertEquals(first.runId(), service.start(id, context, "兵线").runId());
                assertEquals(second.runId(), service.start(id, context, "消耗").runId());
                var third = service.start(id, new TradeAgent.Context("2", "甲", "乙", ""), "消耗");
                assertNotEquals(second.runId(), third.runId());
                assertThrows(ResponseStatusException.class, () -> service.cancel(UUID.randomUUID(), third.runId()));
                service.cancel(id, third.runId());
                gate.countDown();
                await().until(() -> service.status(id, second.runId()).state().equals("DONE"));
                assertEquals("DONE", service.status(id, first.runId()).state());
                assertEquals("STOPPED", service.status(id, third.runId()).state());
                verify(scan, times(2)).scan(eq(id), anyLong(), eq(context), anyString(), any());
            } finally { gate.countDown(); service.close(); }
        }
    }
}
