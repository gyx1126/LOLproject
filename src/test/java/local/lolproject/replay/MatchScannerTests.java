package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import local.lolproject.replay.vision.ReplayVision.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.awaitility.Awaitility.await;

class MatchScannerTests {
    private final UUID id = UUID.randomUUID();
    private final TradeAgent.Context context = new TradeAgent.Context("", "", "", "");
    private final ReviewTools tools = mock(ReviewTools.class);
    private final ReviewWorkflow workflow = mock(ReviewWorkflow.class);
    private final MatchScanner scanner = new MatchScanner(tools, workflow);

    @Test void includesEndBeyondFifteenMinutesAndCapsLongVideos() {
        var times = MatchScanner.times(1673967);
        assertEquals(57, times.size());
        assertEquals(0L, times.getFirst());
        assertEquals(1673867L, times.getLast());
        assertEquals(121, MatchScanner.times(7200100).size());
        assertEquals(List.of(0L), MatchScanner.times(90));
        assertThrows(IllegalArgumentException.class, () -> MatchScanner.times(0));
    }

    private void samples(java.util.function.LongFunction<Health> health) throws Exception {
        when(tools.frame(eq(id), anyLong(), anyLong())).thenAnswer(call -> new UUID(0, call.getArgument(1)));
        when(tools.health(eq(id), any())).thenAnswer(call -> {
            long ms = ((UUID) call.getArgument(1)).getLeastSignificantBits();
            return new TradeReview.Evidence(ms, new Observation(health.apply(ms), Wave.UNKNOWN, Camera.UNKNOWN));
        });
    }

    @Test void unknownMidpointNeverBecomesDamage() throws Exception {
        samples(ms -> ms == 0 ? Health.HIGH : ms < 10000 ? Health.UNKNOWN : Health.LOW);
        var result = scanner.scan(id, 60100, context, "", p -> {});
        assertEquals(1, result.candidates());
        assertEquals("未知", result.segments().getFirst().cause());
        assertNull(result.segments().getFirst().reportId());
        verifyNoInteractions(workflow);
    }

    @Test void neverBridgesAnUnreadableSample() throws Exception {
        samples(ms -> ms == 0 ? Health.HIGH : ms == 1600 ? Health.UNKNOWN : Health.LOW);
        var result = scanner.scan(id, 4900, context, "", p -> {});
        assertEquals(1, result.unreadable());
        assertEquals(0, result.candidates());
        verifyNoInteractions(workflow);
    }

    @Test void limitsAnalysisAndKeepsContactAndReportIds() throws Exception {
        samples(ms -> ms / 1600 % 2 == 0 ? Health.HIGH : Health.LOW);
        var report = UUID.randomUUID();
        when(workflow.window(eq(id), anyLong(), anyLong(), eq(context), eq(""))).thenAnswer(call -> {
            long start = call.getArgument(1);
            long end = call.getArgument(2);
            assertEquals(1600, end - start);
            var damage = new DamageAnalysis.Result("疑似小兵攻击", "", List.of(), List.of(), List.of(), start + 800);
            return new ReviewWorkflow.Result(List.of(), damage, List.of(), report, List.of(), null);
        });
        var result = scanner.scan(id, 12900, context, "", p -> {});
        assertEquals(4, result.candidates());
        assertEquals(4, result.segments().size());
        assertEquals(800, result.segments().getFirst().jumpMs());
        assertEquals(report, result.segments().getFirst().reportId());
        verify(workflow, times(4)).window(any(), anyLong(), anyLong(), any(), any());
    }

    @Test void duplicateStartReusesWorkAndCancellationStopsDispatch(@TempDir Path temp) throws Exception {
        var files = mock(ReplayFiles.class);
        when(files.directory()).thenReturn(temp);
        var catalog = mock(ReplayCatalog.class);
        when(catalog.durationMs(id)).thenReturn(1000L);
        var scan = mock(MatchScanner.class);
        var gate = new CountDownLatch(1);
        when(scan.scan(eq(id), anyLong(), any(), anyString(), any())).thenAnswer(call -> {
            assertTrue(gate.await(5, TimeUnit.SECONDS));
            Consumer<MatchScanner.Progress> update = call.getArgument(4);
            update.accept(new MatchScanner.Progress(1, 2, 0, 0, List.of()));
            return null;
        });
        var db = new SqliteFrameJobStore(temp.resolve("test.db").toString());
        var service = new MatchReviews(files, catalog, scan, new ObjectMapper(), new MatchRunStore(db, new ObjectMapper()));
        try {
            service.start(id, context, "");
            await().until(() -> service.status(id).state().equals("RUNNING"));
            assertEquals("RUNNING", service.start(id, context, "").state());
            service.cancel(id, null);
            gate.countDown();
            await().until(() -> service.status(id).state().equals("STOPPED"));
            verify(scan).scan(eq(id), anyLong(), any(), anyString(), any());
        } finally { service.close(); db.close(); }
    }
}
