package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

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
class FrameJobs implements VideoFrames.Results {
    private static final Logger log = LoggerFactory.getLogger(FrameJobs.class);
    private static final int PENDING_LIMIT = 9;
    private final FrameWorker handler;
    private final RabbitFrames rabbit;

    private final FrameJobStore store;
    private final VideoFrames frames;
    // Wakeups may be coalesced or lost. The database is the durable message queue.
    private final ArrayBlockingQueue<Boolean> wakeups = new ArrayBlockingQueue<>(1);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("frame-job-", 0).factory());

    FrameJobs(FrameJobStore store, VideoFrames frames) {
        this(store, frames, new RabbitSettings(false, 5672, "lol.frames", 1, 1));
    }

    @org.springframework.beans.factory.annotation.Autowired
    FrameJobs(FrameJobStore store, VideoFrames frames, RabbitSettings settings) {
        this.store = store;
        this.frames = frames;
        this.handler = new FrameWorker(store, frames);
        if (settings.enabled() && (!(store instanceof MysqlFrameJobStore mysql) || mysql.outbox == null))
            throw new IllegalArgumentException("RabbitMQ 需要启用 MySQL 任务库");
        rabbit = settings.enabled() ? new RabbitFrames((MysqlFrameJobStore) store, handler, settings) : null;
    }

    @PostConstruct
    void start() {
        if (rabbit == null) worker.execute(this::consume);
        else worker.execute(rabbit::run);
    }

    FrameJob submit(UUID replayId, long atMs) {
        return submit(replayId, atMs, PENDING_LIMIT);
    }

    FrameJob submit(UUID replayId, long atMs, int limit) {
        frames.require(replayId);
        FrameJob job = store.submit(replayId, atMs, limit).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "抽帧队列已满，请稍后重试。"));
        if (job.state() == FrameJob.State.QUEUED) wakeups.offer(true);
        return job;
    }

    FrameDelivery.Status status() { return store.status(PENDING_LIMIT); }

    FrameJob get(UUID id) {
        return store.find(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "抽帧任务不存在，请重新提交。"));
    }

    public byte[] result(UUID id) {
        get(id);
        return store.result(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.CONFLICT, "任务还没有可用画面。"));
    }

    private void consume() {
        while (!worker.isShutdown() && !Thread.currentThread().isInterrupted()) {
            try {
                var next = store.claimNext();
                if (next.isPresent()) {
                    handler.process(next.get());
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
