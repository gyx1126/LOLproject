package local.lolproject.replay;

import java.util.List;
import java.util.UUID;
import local.lolproject.replay.vision.ReplayVision.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewWorkflowTests {
    private final UUID video = UUID.randomUUID();
    private final ReplayCatalog catalog = mock(ReplayCatalog.class);
    private final ReportStore reports = mock(ReportStore.class);
    private final FrameJobs jobs = mock(FrameJobs.class);
    private final FrameObservations observations = mock(FrameObservations.class);
    private final DamageAnalysis damage = mock(DamageAnalysis.class);
    private final ReviewTools tools = new ReviewTools(jobs, observations, damage, reports);
    private final TradeAgent agent = mock(TradeAgent.class);
    private final ReviewWorkflow workflow = new ReviewWorkflow(tools, agent, catalog, reports, new GameKnowledge(mock(KnowledgeIndex.class)));
    private final TradeAgent.Context context = new TradeAgent.Context("", "", "", "");

    ReviewWorkflowTests() {
        when(agent.analyze(any(), any())).thenAnswer(call -> new TradeAgent.Report(call.getArgument(0), "", "", null));
        when(catalog.durationMs(video)).thenReturn(8000L);
    }

    private UUID frame(long at, Health health) throws Exception {
        var id = UUID.randomUUID();
        var job = new FrameJob(id, video, at, FrameJob.State.SUCCEEDED, null);
        when(jobs.submit(video, at)).thenReturn(job);
        when(jobs.get(id)).thenReturn(job);
        when(observations.inspect(id)).thenReturn(new Observation(health, Wave.UNKNOWN, Camera.UNKNOWN));
        return id;
    }

    @Test void stopsAtFirstDropAndPersistsSnapshot() throws Exception {
        frame(0, Health.HIGH);
        var left = frame(1600, Health.HIGH);
        var right = frame(3200, Health.MEDIUM);
        var result = new DamageAnalysis.Result("疑似小兵攻击", "", List.of(), List.of(), List.of(), 3000L);
        when(damage.analyze(eq(video), eq(left), eq(right), any())).thenReturn(result);
        var id = UUID.randomUUID();
        when(reports.save(eq(video), any())).thenReturn(id);
        var response = workflow.run(video, 0, context);
        assertEquals(id, response.reportId());
        assertEquals(3, response.samples().size());
        assertEquals(result, response.damage());
        verify(jobs, never()).submit(video, 4800);
        verify(reports).save(eq(video), argThat(s -> s.beforeJobId().equals(left) && s.afterJobId().equals(right)));
    }

    @Test void neverBridgesUnknownFramesOrInfersFromHistory() throws Exception {
        frame(0, Health.HIGH);
        frame(1600, Health.UNKNOWN);
        frame(3200, Health.LOW);
        frame(4800, Health.LOW);
        when(reports.recentForReplay(video)).thenReturn(List.of(
                new ReportStore.Summary(UUID.randomUUID(), video, 1, "", "", "疑似防御塔攻击", 0, 1600)));
        var response = workflow.run(video, 0, context);
        assertEquals(4, response.samples().size());
        assertEquals(1, response.history().size());
        assertTrue(response.advice().cards().isEmpty());
        assertEquals("未知", response.damage().cause());
        assertNull(response.reportId());
        verifyNoInteractions(damage);
        verify(reports, never()).save(any(), any());
    }

    @Test void unavailableAnalysisDoesNotPolluteHistory() throws Exception {
        frame(7000, Health.HIGH);
        frame(7999, Health.LOW);
        when(damage.analyze(any(), any(), any(), any())).thenReturn(new DamageAnalysis.Result(
                "未知", "离线", List.of(), List.of(), List.of(), null, DamageAnalysis.Origin.UNAVAILABLE));
        assertNull(workflow.run(video, 7000, context).reportId());
        verify(reports, never()).save(any(), any());
    }

    @Test void rejectsInvalidPositionsAndForeignFrames() throws Exception {
        assertThrows(ResponseStatusException.class, () -> workflow.run(video, -1, context));
        assertThrows(ResponseStatusException.class, () -> workflow.run(video, 8000, context));
        var id = frame(0, Health.HIGH);
        assertThrows(ResponseStatusException.class, () -> tools.health(UUID.randomUUID(), id));
        assertThrows(ResponseStatusException.class, () -> tools.frame(video, 0, 0));
        verifyNoInteractions(damage);
    }

    @Test void releasesSlotAfterFailedExtraction() throws Exception {
        var failed = new FrameJob(UUID.randomUUID(), video, 7800, FrameJob.State.FAILED, "error");
        when(jobs.submit(video, 7800)).thenReturn(failed);
        assertThrows(ResponseStatusException.class, () -> workflow.run(video, 7800, context));
        frame(7800, Health.HIGH);
        assertEquals("未知", workflow.run(video, 7800, context).damage().cause());
    }

    @Test void loopFailureKeepsFixedEvidenceAndSavesOnlyOnce() throws Exception {
        frame(0, Health.HIGH);
        frame(1600, Health.LOW);
        var result = new DamageAnalysis.Result("未知","不清晰",List.of(),List.of(),List.of(),null);
        when(damage.analyze(any(),any(),any(),any())).thenReturn(result);
        workflow.loopEnabled = true;
        workflow.loop = mock(ReviewLoop.class);
        when(workflow.loop.run(any(),any(),any(),any(),any(),any(),anyLong()))
                .thenReturn(new ReviewLoop.Outcome(result,null,List.of("E0","回退固定流程")));
        var out = workflow.run(video,0,context);
        assertEquals("未知",out.damage().cause());
        assertEquals("SKIPPED",out.advice().mode());
        verify(reports).save(eq(video),argThat(s -> s.damage().detail().contains("E0")));
    }
}
