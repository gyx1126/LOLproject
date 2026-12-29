package local.lolproject.replay;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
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
    // Wakeups may be coalesced or lost. The database is the durable message queue.
    private final ArrayBlockingQueue<Boolean> wakeups = new ArrayBlockingQueue<>(1);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("frame-job-", 0).factory());

    FrameJobs(FrameJobStore store, ReplayFiles replays, FfmpegFrameExtractor extractor) {
        this.store = store;
        this.replays = replays;
        this.extractor = extractor;
    }

    @PostConstruct
    void start() {
        worker.execute(this::consume);
    }

    FrameJob submit(UUID replayId, long atMs) {
        replays.require(replayId);
        FrameJob job = store.submit(replayId, atMs, PENDING_LIMIT).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "抽帧队列已满，请稍后重试。"));
        if (job.state() == FrameJob.State.QUEUED) wakeups.offer(true);
        return job;
    }

    FrameDelivery.Status status() { return store.status(PENDING_LIMIT); }

    FrameJob get(UUID id) {
        return store.find(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "抽帧任务不存在，请重新提交。"));
    }

    byte[] result(UUID id) {
        get(id);
        return store.result(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.CONFLICT, "任务还没有可用画面。"));
    }

    private void consume() {
        while (!worker.isShutdown() && !Thread.currentThread().isInterrupted()) {
            try {
                var next = store.claimNext();
                if (next.isPresent()) {
                    runJob(next.get());
                    continue;
                }
            } catch (RuntimeException failure) {
                log.error("Unable to process a persisted frame job", failure);
            }
            try {
                wakeups.poll(150, TimeUnit.MILLISECONDS);
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runJob(FrameJobStore.Claim claim) {
        FrameJob job = claim.job();
        byte[] png;
        try {
            png = extractor.extractQueued(replays.require(job.replayId()), job.atMs());
        } catch (ResponseStatusException failure) {
            fail(claim, failure.getReason() == null ? FAILED_MESSAGE : failure.getReason(),
                    failure.getStatusCode().is5xxServerError() || failure.getStatusCode().value() == 429);
            return;
        } catch (IOException | RuntimeException failure) {
            log.warn("Frame job {} failed at {} ms", job.id(), job.atMs(), failure);
            fail(claim, FAILED_MESSAGE, failure instanceof IOException);
            return;
        }
        if (!Thread.currentThread().isInterrupted()) {
            store.complete(claim, png);
        }
    }

    private void fail(FrameJobStore.Claim claim, String message, boolean transientError) {
        if (!Thread.currentThread().isInterrupted()) {
            store.reject(claim, message, transientError);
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
