package local.lolproject.replay;

import java.util.*;
import java.util.concurrent.*;
import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.ReplayVision.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewLoopTests {
    private final LocalVisionChat planner = mock(LocalVisionChat.class);
    private final LoopFrames frames = mock(LoopFrames.class);
    private final GameKnowledge rag = mock(GameKnowledge.class);
    private final ReviewLoop loop = new ReviewLoop(planner,frames,rag);
    private final TradeReview review = TradeReview.compare(sample(0,450),sample(1600,350));
    private final DamageEvidence evidence = new DamageEvidence(List.of(review.before(),review.after()));
    private final DamageAnalysis.Result base = evidence.result("未知","未确认");
    private final LoopFrames.Batch batch = new LoopFrames.Batch(evidence,List.of());

    private TradeReview.Evidence sample(long ms,int fill) {
        return new TradeReview.Evidence(ms,new Observation(Health.HIGH,Wave.UNKNOWN,Camera.UNKNOWN,
                new HealthFill(fill,fill,470)));
    }

    private ReviewLoop.Outcome run(long limit) throws InterruptedException {
        return loop.run(UUID.randomUUID(),review,base,new TradeAgent.Context("","","",""),null,"",limit);
    }

    @Test void boundActionsAndGroundRag() throws Exception {
        when(planner.choose(any(),any())).thenReturn("SAMPLE","VERIFY","RAG");
        when(frames.sample(any(),any())).thenReturn(batch);
        var hit = evidence.result("疑似防御塔攻击","双血条");
        when(frames.verify(batch)).thenReturn(Optional.of(hit));
        when(rag.advise(any(),eq(hit),isNull(),anyString())).thenReturn(GameKnowledge.unknown());
        var result = run(2000);
        assertSame(hit,result.damage());
        assertEquals("END",result.trace().getLast());
        verify(planner,times(3)).choose(any(),any());
        verify(rag).advise(any(),eq(hit),isNull(),anyString());
    }

    @Test void failedRetrievalIsNotRetriedOrAllowedToReplaceEvidence() throws Exception {
        var confirmed = evidence.result("疑似防御塔攻击","双血条");
        when(planner.choose(any(),any())).thenReturn("RAG");
        when(rag.advise(any(),any(),any(),anyString())).thenThrow(new IllegalStateException());
        var out = loop.run(UUID.randomUUID(),review,confirmed,null,null,"",2000);
        assertSame(confirmed,out.damage());
        assertEquals("SKIPPED",out.advice().mode());
        verify(rag).advise(any(),any(),any(),anyString());
    }

    @Test void noEvidenceOrEarlyEndNeverUsesRag() throws Exception {
        when(planner.choose(any(),any())).thenReturn("END","SAMPLE","VERIFY");
        when(frames.sample(any(),any())).thenReturn(batch);
        for (int i=0;i<2;i++) assertEquals("未知",run(2000).damage().cause());
        verifyNoInteractions(rag);
    }

    @Test void repeatInvalidAndExceptionFallBack() throws Exception {
        when(planner.choose(any(),any())).thenReturn("SAMPLE","SAMPLE","DELETE")
                .thenThrow(new java.io.IOException());
        when(frames.sample(any(),any())).thenReturn(batch);
        for (int i=0;i<3;i++) {
            var out = run(2000);
            assertNull(out.advice());
            assertSame(base,out.damage());
        }
        verify(frames).sample(any(),any());
        verifyNoInteractions(rag);
    }

    @Test void timeoutAndCallerCancellationInterruptBlockedAction() throws Exception {
        var started = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        when(planner.choose(any(),any())).thenAnswer(call -> {
            started.countDown();
            try { Thread.sleep(5000); return "END"; }
            finally { exited.countDown(); }
        });
        var task = new FutureTask<>(() -> run(3000));
        var thread = Thread.startVirtualThread(task);
        assertTrue(started.await(2,TimeUnit.SECONDS));
        thread.interrupt();
        assertInstanceOf(InterruptedException.class,assertThrows(ExecutionException.class,task::get).getCause());
        assertTrue(exited.await(2,TimeUnit.SECONDS));
        var independent = new ReviewLoop(planner,frames,rag);
        var expired = independent.run(UUID.randomUUID(),review,base,null,null,"",100);
        assertTrue(expired.trace().getLast().contains("超时"));
        verifyNoInteractions(frames,rag);
    }
}
