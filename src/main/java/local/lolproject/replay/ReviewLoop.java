package local.lolproject.replay;

import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

@Component
class ReviewLoop {
    record Outcome(DamageAnalysis.Result damage, GameKnowledge.Advice advice, List<String> trace) {}
    private final LocalVisionChat planner;
    private final LoopFrames frames;
    private final GameKnowledge knowledge;
    private final Semaphore slot = new Semaphore(1);

    ReviewLoop(LocalVisionChat planner, LoopFrames frames, GameKnowledge knowledge) {
        this.planner = planner;
        this.frames = frames;
        this.knowledge = knowledge;
    }

    Outcome run(UUID replay, TradeReview review, DamageAnalysis.Result base, TradeAgent.Context context,
                TradeAgent.Example example, String focus, long timeoutMs) throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var trace = new CopyOnWriteArrayList<String>();
        var task = new FutureTask<Outcome>(() -> {
            if (!slot.tryAcquire()) throw new IllegalStateException("busy");
            try {
                return decide(replay, review, base, context, example, focus, trace);
            } finally {
                slot.release();
            }
        });
        Thread.startVirtualThread(task);
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            if (e.getCause() instanceof InterruptedException || e.getCause() instanceof CancellationException)
                throw new InterruptedException();
            trace.add(e instanceof TimeoutException ? "超时，回退固定流程" : "动作异常，回退固定流程");
            return new Outcome(base, trace.contains("RAG") ? GameKnowledge.unknown() : null, List.copyOf(trace));
        } finally {
            task.cancel(true);
        }
    }

    private Outcome decide(UUID replay, TradeReview review, DamageAnalysis.Result base,
                           TradeAgent.Context context, TradeAgent.Example example, String focus,
                           List<String> trace) throws Exception {
        var result = base;
        var advice = GameKnowledge.unknown();
        LoopFrames.Batch batch = null;
        var used = new HashSet<String>();
        trace.add("E0 " + review.before().atMs() + "-" + review.after().atMs() + "ms");
        for (int round = 0; round < 4; round++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String next = null;
            if (!"未知".equals(result.cause()) && !used.contains("RAG")) next = "RAG";
            else if ("未知".equals(result.cause()) && LoopFrames.eligible(review) && !used.contains("VERIFY"))
                next = batch == null ? "SAMPLE" : "VERIFY";
            var allowed = next == null ? List.of("END") : List.of(next, "END");
            String action = next == null ? "END" : planner.choose(allowed,
                    "来源=" + result.cause() + " 已执行=" + trace + " 可选=" + allowed);
            if (!allowed.contains(action) || !used.add(action)) throw new IllegalArgumentException();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            trace.add(action);
            switch (action) {
                case "SAMPLE" -> {
                    batch = frames.sample(replay, review);
                    trace.add("E1 掉血=" + batch.evidence().hasDrop() + " 可见目标帧="
                            + batch.views().stream().filter(v -> v.scene() != null).count()
                            + " " + batch.evidence().frames().stream().map(TradeReview.Evidence::atMs).toList());
                }
                case "VERIFY" -> {
                    result = frames.verify(batch).orElse(base);
                    trace.add("E1 局部塔弹与双血条复核 " + result.cause());
                }
                case "RAG" -> advice = knowledge.advise(context, result, example, focus);
                case "END" -> { return new Outcome(result, advice, List.copyOf(trace)); }
                default -> throw new IllegalArgumentException();
            }
        }
        throw new IllegalStateException("round limit");
    }
}
