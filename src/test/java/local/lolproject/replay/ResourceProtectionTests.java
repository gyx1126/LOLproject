package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import local.lolproject.replay.video.VideoFrames;
import local.lolproject.replay.vision.ReplayVision;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.awaitility.Awaitility.await;

class ResourceProtectionTests {
    private final DecodeBudget budget = new DecodeBudget(new RabbitSettings(false, 5672, "test", 1, 1));

    @Test void concurrentBurstAndFractionalRefill() throws Exception {
        var time = new AtomicLong();
        var bucket = new TokenBucket(4, 500, time::get);
        var accepted = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 30; i++) pool.submit(() -> {
                if (bucket.take()) accepted.incrementAndGet();
            });
        }
        assertEquals(4, accepted.get());
        time.set(499);
        assertFalse(bucket.take());
        time.incrementAndGet();
        assertTrue(bucket.take());
        assertFalse(bucket.take());
        time.set(100000);
        for (int i = 0; i < 4; i++) assertTrue(bucket.take());
        assertFalse(bucket.take());
    }

    @Test void timedOutWaiterDoesNotReleaseSomeoneElsesSlot() throws Exception {
        try (var slot = budget.acquire(0, TimeUnit.MILLISECONDS)) {
            var busy = assertThrows(ResponseStatusException.class, () -> budget.acquire(5, TimeUnit.MILLISECONDS));
            assertEquals(429, busy.getStatusCode().value());
            assertThrows(ResponseStatusException.class, () -> budget.acquire(0, TimeUnit.MILLISECONDS));
        }
        try (var slot = budget.acquire(0, TimeUnit.MILLISECONDS)) {
            assertThrows(ResponseStatusException.class, () -> budget.acquire(0, TimeUnit.MILLISECONDS));
        }
    }

    @Test void zeroAdmissionStillReturnsExistingJob(@TempDir Path dir) throws Exception {
        try (var db = new SqliteFrameJobStore(dir.resolve("jobs.db").toString())) {
            var id = UUID.randomUUID();
            var first = db.submit(id, 500, 4).orElseThrow();
            assertEquals(first, db.submit(id, 500, 0).orElseThrow());
            assertTrue(db.submit(id, 600, 0).isEmpty());
            for (int i = 1; i <= 3; i++) assertTrue(db.submit(id, i, 4).isPresent());
            assertTrue(db.submit(id, 4, 4).isEmpty());
            assertTrue(db.submit(id, 4, 9).isPresent());
        }
    }

    @Test void timeoutAndCancellationFreeWorkerAndDecodePermit(@TempDir Path dir) throws Exception {
        var id = UUID.randomUUID();
        var files = new ReplayFiles(dir.toString());
        Files.createFile(files.path(id));
        var catalog = mock(ReplayCatalog.class);
        when(catalog.durationMs(id)).thenReturn(2000L);
        var scan = mock(MatchScanner.class);
        var started = new LinkedBlockingQueue<String>();
        var released = new LinkedBlockingQueue<String>();
        when(scan.scan(eq(id), anyLong(), any(), anyString(), any())).thenAnswer(call -> {
            String focus = call.getArgument(3);
            try (var permit = budget.acquire(0, TimeUnit.MILLISECONDS)) {
                started.add(focus);
                if (!focus.equals("finish")) Thread.sleep(30000);
                return new MatchScanner.Progress(2, 2, 0, 0, List.of());
            } finally { released.add(focus); }
        });
        try (var db = new SqliteFrameJobStore(dir.resolve("runs.db").toString())) {
            var json = new ObjectMapper();
            var service = new MatchReviews(files, catalog, scan, json, new MatchRunStore(db, json));
            var context = new TradeAgent.Context("", "", "", "");
            try {
                service.timeoutSeconds = 1;
                var timeout = service.start(id, context, "timeout");
                assertEquals("timeout", released.poll(5, TimeUnit.SECONDS));
                assertEquals("FAILED", service.status(id, timeout.runId()).state());
                service.timeoutSeconds = 20;
                started.clear();
                var cancel = service.start(id, context, "cancel");
                assertEquals("cancel", started.poll(5, TimeUnit.SECONDS));
                service.cancel(id, cancel.runId());
                assertEquals("cancel", released.poll(2, TimeUnit.SECONDS));
                var last = service.start(id, context, "finish");
                await().until(() -> service.status(id, last.runId()).state().equals("DONE"));
                assertEquals("STOPPED", service.status(id, cancel.runId()).state());
            } finally { service.close(); }
        }
    }

    @Test void interruptedInferenceReleasesSingleModelSlot() throws Exception {
        var image = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        var media = mock(VideoFrames.class);
        when(media.image(any(), anyLong())).thenReturn(image);
        var vision = mock(ReplayVision.class);
        var high = new ReplayVision.Observation(ReplayVision.Health.HIGH, ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN);
        var low = new ReplayVision.Observation(ReplayVision.Health.LOW, ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN);
        when(vision.inspect(any())).thenReturn(high, low, low, low, low, high, low);
        var review = TradeReview.compare(new TradeReview.Evidence(0, high), new TradeReview.Evidence(800, low));
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        DamageModel model = frames -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                Thread.sleep(15000);
            }
            return new DamageModel.Finding(DamageModel.Source.UNKNOWN, 1, false, false, false);
        };
        var analysis = new DamageAnalysis(media, job -> bytes.toByteArray(), vision, model);
        var id = UUID.randomUUID();
        var worker = Thread.ofVirtual().start(() -> analysis.analyze(id, id, id, review));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(DamageAnalysis.Origin.UNAVAILABLE, analysis.analyze(id, id, id, review).origin());
            assertEquals(1, calls.get());
        } finally {
            worker.interrupt();
            worker.join(3000);
        }
        assertFalse(worker.isAlive());
        assertEquals(DamageAnalysis.Origin.MODEL, analysis.analyze(id, id, id, review).origin());
        assertEquals(2, calls.get());
    }

    @Test void detachedTimerCannotInterruptNextTask() {
        var old = new ActiveReview(UUID.randomUUID());
        old.detach();
        old.interrupt();
        assertFalse(Thread.interrupted());
    }
}
