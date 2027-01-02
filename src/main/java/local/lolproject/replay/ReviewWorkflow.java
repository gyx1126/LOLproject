package local.lolproject.replay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ReviewWorkflow {
    record Result(List<TradeReview.Evidence> samples, DamageAnalysis.Result damage,
                  List<ReportStore.Summary> history, UUID reportId, List<String> steps, GameKnowledge.Advice advice) {}

    @org.springframework.beans.factory.annotation.Autowired
    ReviewLoop loop;
    @org.springframework.beans.factory.annotation.Value("${replay.agent.loop:false}")
    boolean loopEnabled;

    private final ReviewTools tools;
    private final TradeAgent agent;
    private final ReplayCatalog catalog;
    private final ReportStore reports;
    private final GameKnowledge knowledge;
    private final Semaphore slot = new Semaphore(1);

    ReviewWorkflow(ReviewTools tools, TradeAgent agent, ReplayCatalog catalog, ReportStore reports, GameKnowledge knowledge) {
        this.knowledge = knowledge;
        this.tools = tools;
        this.agent = agent;
        this.catalog = catalog;
        this.reports = reports;
    }

    Result run(UUID replay, long start, TradeAgent.Context context) throws IOException, InterruptedException {
        return run(replay, start, context, "");
    }

    Result run(UUID replay, long start, TradeAgent.Context context, String focus) throws IOException, InterruptedException {
        long duration = catalog.durationMs(replay);
        if (duration <= 0 || start < 0 || start >= duration)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请在有效录像范围内选择起点。");
        return window(replay, start, duration - 1, context, focus);
    }

    Result window(UUID replay, long start, long end, TradeAgent.Context context, String focus)
            throws IOException, InterruptedException {
        return window(replay, start, end, context, focus, reports::save);
    }

    interface Writer { UUID save(UUID replay, ReportStore.Snapshot snapshot) throws IOException; }

    Result window(UUID replay, long start, long end, TradeAgent.Context context, String focus, Writer writer)
            throws IOException, InterruptedException {
        if (!slot.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "已有自动复盘正在运行，请稍后再试。");
        try {
            return scan(replay, start, end, context, focus, writer);
        } finally {
            slot.release();
        }
    }

    private Result scan(UUID replay, long start, long end, TradeAgent.Context context, String focus, Writer writer)
            throws IOException, InterruptedException {
        var steps = new ArrayList<String>();
        var samples = new ArrayList<TradeReview.Evidence>();
        var history = tools.history(replay);
        steps.add("读取同一录像的历史报告 " + history.size() + " 份");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        UUID previous = null;
        long at = start;
        for (int i = 0; i < 4; i++) {
            var id = tools.frame(replay, at, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            var sample = tools.health(replay, id);
            samples.add(sample);
            steps.add("抽帧并读取血条 " + at + " ms");
            if (previous != null) {
                var review = TradeReview.compare(samples.get(i - 1), sample);
                if (review.hasDrop()) {
                    var result = tools.analyzeDamage(replay, previous, id);
                    steps.add("发现血条下降，补帧核对伤害");
                    UUID saved = null;
                    var advice = GameKnowledge.unknown();
                    if (result.origin() != DamageAnalysis.Origin.UNAVAILABLE) {
                        var trade = agent.analyze(review, context);
                        if (loopEnabled) {
                            var outcome = loop.run(replay, review, result, context, trade.example(), focus, 15000);
                            steps.addAll(outcome.trace());
                            var d = outcome.damage();
                            result = new DamageAnalysis.Result(d.cause(), d.detail() + " [Loop "
                                    + String.join(" → ", outcome.trace()) + "]", d.times(), d.health(),
                                    d.fills(), d.contactMs(), d.origin());
                            advice = outcome.advice();
                        }
                        if (!loopEnabled || advice == null)
                            advice = knowledge.advise(context, result, trade.example(), focus);
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        steps.add(advice.mode().equals("SKIPPED") ? "本次未检索知识"
                                : "检索本机知识，选取 " + advice.cards().size() + " 条参考");
                        saved = writer.save(replay, new ReportStore.Snapshot(previous, id, context,
                                trade, result, advice));
                        steps.add("保存复盘报告");
                    }
                    return new Result(samples, result, history, saved, steps, advice);
                }
            }
            if (end - at < 400) break;
            previous = id;
            at += Math.min(1600, end - at);
        }
        steps.add("未确认血条下降，跳过伤害分析");
        var unknown = new DamageAnalysis.Result("未知", "当前片段没有足够的掉血证据，请核对血条或调整起点。",
                List.of(), List.of(), List.of(), null);
        return new Result(samples, unknown, history, null, steps, GameKnowledge.unknown());
    }
}
