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
                  List<ReportStore.Summary> history, UUID reportId, List<String> steps) {}

    private final ReviewTools tools;
    private final TradeAgent agent;
    private final ReplayCatalog catalog;
    private final ReportStore reports;
    private final Semaphore slot = new Semaphore(1);

    ReviewWorkflow(ReviewTools tools, TradeAgent agent, ReplayCatalog catalog, ReportStore reports) {
        this.tools = tools;
        this.agent = agent;
        this.catalog = catalog;
        this.reports = reports;
    }

    Result run(UUID replay, long start, TradeAgent.Context context) throws IOException, InterruptedException {
        long duration = catalog.durationMs(replay);
        if (duration <= 0 || start < 0 || start >= duration)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请在有效录像范围内选择起点。");
        if (!slot.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "已有自动复盘正在运行，请稍后再试。");
        try {
            return scan(replay, start, duration - 1, context);
        } finally {
            slot.release();
        }
    }

    private Result scan(UUID replay, long start, long end, TradeAgent.Context context)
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
                    if (result.origin() != DamageAnalysis.Origin.UNAVAILABLE) {
                        saved = reports.save(replay, new ReportStore.Snapshot(previous, id, context,
                                agent.analyze(review, context), result));
                        steps.add("保存复盘报告");
                    }
                    return new Result(samples, result, history, saved, steps);
                }
            }
            if (end - at < 400) break;
            previous = id;
            at += Math.min(1600, end - at);
        }
        steps.add("未确认血条下降，跳过伤害分析");
        var unknown = new DamageAnalysis.Result("未知", "当前片段没有足够的掉血证据，请核对血条或调整起点。",
                List.of(), List.of(), List.of(), null);
        return new Result(samples, unknown, history, null, steps);
    }
}
