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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class TradeReviewController {
    private final FrameJobs jobs;
    private final FrameObservations observations;

    TradeReviewController(FrameJobs jobs, FrameObservations observations) {
        this.jobs = jobs;
        this.observations = observations;
    }

    @GetMapping("/api/replays/{replayId}/trade-review")
    ResponseEntity<TradeReview> review(@PathVariable UUID replayId,
                                      @RequestParam UUID beforeJobId, @RequestParam UUID afterJobId) throws IOException {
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
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TradeReview.compare(first, last));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }
}
