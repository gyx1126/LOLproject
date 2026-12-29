package local.lolproject.replay;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class FrameJobs {
    private static final Logger log = LoggerFactory.getLogger(FrameJobs.class);
    private static final int PENDING_LIMIT = 9;
    private static final String FAILED_MESSAGE = "抽帧失败，请重试。";

    private final FrameJobStore store;
    private final ReplayFiles replays;
    private final FfmpegFrameExtractor extractor;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("frame-job-", 0).factory());

    FrameJobs(FrameJobStore store, ReplayFiles replays, FfmpegFrameExtractor extractor) {
        this.store = store;
        this.replays = replays;
        this.extractor = extractor;
    }

    @PostConstruct
    void start() {
        worker.scheduleWithFixedDelay(this::poll, 0, 150, TimeUnit.MILLISECONDS);
    }

    FrameJob submit(UUID replayId, long atMs) {
        replays.require(replayId);
        return store.submit(replayId, atMs, PENDING_LIMIT).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "抽帧队列已满，请稍后重试。"));
    }

    FrameJob get(UUID id) {
        return store.find(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "抽帧任务不存在，请重新提交。"));
    }

    byte[] result(UUID id) {
        get(id);
        return store.result(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.CONFLICT, "任务还没有可用画面。"));
    }

    private void poll() {
        try {
            store.claimNext().ifPresent(this::runJob);
        } catch (RuntimeException failure) {
            log.error("Unable to process a persisted frame job", failure);
        }
    }

    private void runJob(FrameJobStore.Claim claim) {
        FrameJob job = claim.job();
        byte[] png;
        try {
            png = extractor.extractQueued(replays.require(job.replayId()), job.atMs());
        } catch (ResponseStatusException failure) {
            fail(claim, failure.getReason() == null ? FAILED_MESSAGE : failure.getReason());
            return;
        } catch (IOException | RuntimeException failure) {
            log.warn("Frame job {} failed at {} ms", job.id(), job.atMs(), failure);
            fail(claim, FAILED_MESSAGE);
            return;
        }
        if (!Thread.currentThread().isInterrupted()) {
            store.complete(claim, png);
        }
    }

    private void fail(FrameJobStore.Claim claim, String message) {
        if (!Thread.currentThread().isInterrupted()) {
            store.fail(claim, message);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
        try {
            if (!worker.awaitTermination(10, TimeUnit.SECONDS)) {
                log.warn("Frame worker is still stopping");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
