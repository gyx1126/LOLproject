package local.lolproject.replay;

import java.io.IOException;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class TradeReviewController {
    private final FrameJobs jobs;
    private final FrameObservations observations;

    private final TradeAgent agent;
    private final DamageAnalysis damage;
    private final ReportStore reports;

    TradeReviewController(FrameJobs jobs, FrameObservations observations, TradeAgent agent, DamageAnalysis damage,
                          ReportStore reports) {
        this.reports = reports;
        this.damage = damage;
        this.agent = agent;
        this.jobs = jobs;
        this.observations = observations;
    }

    @GetMapping("/api/replays/{replayId}/trade-review")
    ResponseEntity<TradeReview> review(@PathVariable UUID replayId,
                                      @RequestParam UUID beforeJobId, @RequestParam UUID afterJobId) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(inspect(replayId, beforeJobId, afterJobId));
    }

    @GetMapping("/api/replays/{replayId}/trade-analysis")
    ResponseEntity<TradeAgent.Report> analyze(@PathVariable UUID replayId, @RequestParam UUID beforeJobId,
            @RequestParam UUID afterJobId, @RequestParam(defaultValue = "") String patch,
            @RequestParam(defaultValue = "") String hero, @RequestParam(defaultValue = "") String opponent,
            @RequestParam(defaultValue = "") String lane) throws IOException {
        var context = new TradeAgent.Context(patch.strip(), hero.strip(), opponent.strip(), lane.strip());
        var review = inspect(replayId, beforeJobId, afterJobId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(agent.analyze(review, context));
    }

    @PostMapping("/api/replays/{replayId}/damage-analysis")
    ResponseEntity<DamageAnalysis.Result> damage(@PathVariable UUID replayId, @RequestParam UUID beforeJobId,
            @RequestParam UUID afterJobId, @RequestParam(defaultValue = "") String patch,
            @RequestParam(defaultValue = "") String hero, @RequestParam(defaultValue = "") String opponent,
            @RequestParam(defaultValue = "") String lane) throws IOException {
        if (hero.length() > 64 || opponent.length() > 64 || patch.length() > 64 || lane.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "复盘条件最多 64 个字符");
        }
        var review = inspect(replayId, beforeJobId, afterJobId);
        var context = new TradeAgent.Context(patch.strip(), hero.strip(), opponent.strip(), lane.strip());
        var result = damage.analyze(replayId, beforeJobId, afterJobId, review);
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (result.origin() != DamageAnalysis.Origin.UNAVAILABLE) {
            var snapshot = new ReportStore.Snapshot(beforeJobId, afterJobId, context, agent.analyze(review, context), result);
            UUID id = reports.save(replayId, snapshot);
            response.header("X-Report-Id", id.toString());
        }
        return response.body(result);
    }

    private TradeReview inspect(UUID replayId, UUID beforeJobId, UUID afterJobId) throws IOException {
        FrameJob before = jobs.get(beforeJobId);
        FrameJob after = jobs.get(afterJobId);
        if (!before.replayId().equals(replayId) || !after.replayId().equals(replayId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "前后画面必须来自当前录像。");
        }
        if (before.atMs() >= after.atMs()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "换血前的时间必须早于换血后。");
        }
        var first = new TradeReview.Evidence(before.atMs(), observations.inspect(before.id()));
        var last = new TradeReview.Evidence(after.atMs(), observations.inspect(after.id()));
        return TradeReview.compare(first, last);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }
}
