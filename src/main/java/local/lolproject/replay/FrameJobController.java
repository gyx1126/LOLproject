package local.lolproject.replay;

import java.net.URI;
import java.util.UUID;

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
    private final ReplayFiles replays;
    private final FrameJobs jobs;

    FrameJobController(ReplayFiles replays, FrameJobs jobs) {
        this.replays = replays;
        this.jobs = jobs;
    }

    @PostMapping("/api/replays/{replayId}/frame-jobs")
    ResponseEntity<JobView> submit(@PathVariable UUID replayId, @RequestParam long atMs) {
        if (atMs < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像时间不能小于零。");
        }
        JobView view = JobView.from(jobs.submit(replays.require(replayId), atMs));
        HttpStatus status = view.state() == FrameJobs.State.SUCCEEDED ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).location(view.statusUrl()).cacheControl(CacheControl.noStore()).body(view);
    }

    @GetMapping("/api/frame-jobs/{id}")
    ResponseEntity<JobView> status(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(JobView.from(jobs.get(id)));
    }

    @GetMapping("/api/frame-jobs/{id}/result")
    ResponseEntity<byte[]> result(@PathVariable UUID id) {
        FrameJobs.Job job = jobs.get(id);
        if (job.state() != FrameJobs.State.SUCCEEDED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "任务还没有可用画面。");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG).body(job.png());
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }

    record JobView(UUID id, long atMs, FrameJobs.State state, URI statusUrl, URI resultUrl, String error) {
        static JobView from(FrameJobs.Job job) {
            URI statusUrl = URI.create("/api/frame-jobs/" + job.id());
            URI resultUrl = job.state() == FrameJobs.State.SUCCEEDED ? URI.create(statusUrl + "/result") : null;
            return new JobView(job.id(), job.atMs(), job.state(), statusUrl, resultUrl, job.error());
        }
    }
}
