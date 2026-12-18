package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class FrameJobs {
    private static final Logger log = LoggerFactory.getLogger(FrameJobs.class);
    private static final int QUEUE_CAPACITY = 8;
    private static final int HISTORY_LIMIT = 32;
    private static final long RESULT_BUDGET = 32L * 1024 * 1024;
    private static final String FAILED_MESSAGE = "抽帧失败，请重试。";

    private final FfmpegFrameExtractor extractor;
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().name("frame-job-", 0).factory());
    private long retainedBytes;

    FrameJobs(FfmpegFrameExtractor extractor) {
        this.extractor = extractor;
    }

    synchronized Job submit(Path replay, long atMs) {
        for (Job job : jobs.values()) {
            if (job.replay().equals(replay) && job.atMs() == atMs && job.state() != State.FAILED) {
                return job;
            }
        }
        Job job = new Job(UUID.randomUUID(), replay, atMs, State.QUEUED, null, null);
        jobs.put(job.id(), job);
        try {
            worker.execute(() -> runJob(job));
        } catch (RejectedExecutionException full) {
            jobs.remove(job.id());
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "抽帧队列已满，请稍后重试。");
        }
        trimHistory(job.id());
        return job;
    }

    synchronized Job get(UUID id) {
        Job job = jobs.get(id);
        if (job == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "抽帧任务不存在，请重新提交。");
        }
        return job;
    }

    private void runJob(Job job) {
        update(job.with(State.RUNNING, null, null));
        try {
            byte[] png = extractor.extractQueued(job.replay(), job.atMs());
            update(job.with(State.SUCCEEDED, png, null));
        } catch (ResponseStatusException failure) {
            String message = failure.getReason() == null ? FAILED_MESSAGE : failure.getReason();
            update(job.with(State.FAILED, null, message));
        } catch (IOException | RuntimeException failure) {
            log.warn("Frame job {} failed at {} ms", job.id(), job.atMs(), failure);
            update(job.with(State.FAILED, null, FAILED_MESSAGE));
        }
    }

    private synchronized void update(Job updated) {
        jobs.put(updated.id(), updated);
        retainedBytes += updated.resultSize();
        trimHistory(updated.id());
    }

    private void trimHistory(UUID keep) {
        var entries = jobs.values().iterator();
        while ((jobs.size() > HISTORY_LIMIT || retainedBytes > RESULT_BUDGET) && entries.hasNext()) {
            Job candidate = entries.next();
            if (!candidate.id().equals(keep) && candidate.finished()) {
                retainedBytes -= candidate.resultSize();
                entries.remove();
            }
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }

    enum State {
        QUEUED, RUNNING, SUCCEEDED, FAILED
    }

    record Job(UUID id, Path replay, long atMs, State state, byte[] png, String error) {
        Job with(State next, byte[] result, String message) {
            return new Job(id, replay, atMs, next, result, message);
        }

        boolean finished() {
            return state == State.SUCCEEDED || state == State.FAILED;
        }

        int resultSize() {
            return png == null ? 0 : png.length;
        }
    }
}
