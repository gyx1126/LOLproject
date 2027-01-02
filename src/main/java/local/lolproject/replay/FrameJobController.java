package local.lolproject.replay;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

import local.lolproject.replay.vision.ReplayVision;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
class FrameJobController {
    private final FrameJobs jobs;
    private final TokenBucket requests = new TokenBucket(4, 500_000_000L, System::nanoTime);
    private final FrameObservations observations;

    FrameJobController(FrameJobs jobs, FrameObservations observations) {
        this.jobs = jobs;
        this.observations = observations;
    }

    @PostMapping("/api/replays/{replayId}/frame-jobs")
    ResponseEntity<JobView> submit(@PathVariable UUID replayId, @RequestParam long atMs) {
        if (atMs < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像时间不能小于零。");
        }
        JobView view = JobView.from(jobs.submit(replayId, atMs, requests.take() ? 4 : 0));
        HttpStatus status = view.state() == FrameJob.State.SUCCEEDED ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).location(view.statusUrl()).cacheControl(CacheControl.noStore()).body(view);
    }

    @GetMapping("/api/frame-jobs/queue")
    ResponseEntity<FrameDelivery.Status> queue() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.status());
    }

    @GetMapping("/api/frame-jobs/{id}")
    ResponseEntity<JobView> status(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(JobView.from(jobs.get(id)));
    }

    @GetMapping("/api/frame-jobs/{id}/result")
    ResponseEntity<byte[]> result(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG).body(jobs.result(id));
    }

    @GetMapping("/api/frame-jobs/{id}/observations")
    ResponseEntity<ReplayVision.Observation> observations(@PathVariable UUID id) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(observations.inspect(id));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> requestFailed(ResponseStatusException failure) {
        var response = ResponseEntity.status(failure.getStatusCode());
        if (failure.getStatusCode().value() == 429) {
            response.header("Retry-After", "1");
            failure.getBody().setDetail("抽帧繁忙，请在 1 秒后重试。");
        }
        return response.body(failure.getBody());
    }

    record JobView(UUID id, long atMs, FrameJob.State state, URI statusUrl, URI resultUrl, String error) {
        static JobView from(FrameJob job) {
            URI statusUrl = URI.create("/api/frame-jobs/" + job.id());
            URI resultUrl = job.state() == FrameJob.State.SUCCEEDED ? URI.create(statusUrl + "/result") : null;
            return new JobView(job.id(), job.atMs(), job.state(), statusUrl, resultUrl, job.error());
        }
    }
}
