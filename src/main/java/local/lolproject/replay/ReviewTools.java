package local.lolproject.replay;

import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class ReviewTools {
    private final FrameJobs jobs;
    private final FrameObservations observations;
    private final DamageAnalysis damage;
    private final ReportStore reports;

    ReviewTools(FrameJobs jobs, FrameObservations observations, DamageAnalysis damage, ReportStore reports) {
        this.jobs = jobs;
        this.observations = observations;
        this.damage = damage;
        this.reports = reports;
    }

    @Tool("从本地录像的指定毫秒提取画面，返回任务编号，不返回图像")
    public UUID frame(UUID replayId, long atMs, long waitMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(waitMs, 45000));
        if (waitMs <= 0) throw timeout();
        FrameJob job = jobs.submit(replayId, atMs);
        while (job.state() != FrameJob.State.SUCCEEDED) {
            if (job.state() == FrameJob.State.FAILED)
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "抽帧失败，请检查录像后重试。");
            if (System.nanoTime() >= deadline) throw timeout();
            Thread.sleep(150);
            job = jobs.get(job.id());
        }
        return job.id();
    }

    private static ResponseStatusException timeout() {
        return new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "等待抽帧超时，已提交的任务仍可在录像历史中查看。");
    }

    @Tool("读取当前录像已完成抽帧的血量和可见信息")
    public TradeReview.Evidence health(UUID replayId, UUID jobId) throws IOException {
        var job = jobs.get(jobId);
        if (!job.replayId().equals(replayId))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "画面必须来自当前录像。");
        return new TradeReview.Evidence(job.atMs(), observations.inspect(jobId));
    }

    @Tool("核对同一录像先后两帧并补帧分析伤害，无法判断时返回未知")
    public DamageAnalysis.Result analyzeDamage(UUID replayId, UUID before, UUID after) throws IOException {
        var review = TradeReview.compare(health(replayId, before), health(replayId, after));
        return damage.analyze(replayId, before, after, review);
    }

    @Tool("只读查询当前录像最近三份复盘摘要，不能作为本次命中证据")
    public List<ReportStore.Summary> history(UUID replayId) {
        return reports.recentForReplay(replayId);
    }
}
