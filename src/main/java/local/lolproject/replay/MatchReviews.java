package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import local.lolproject.replay.MatchRunStore.Status;

@Service
class MatchReviews {
    private final ReplayFiles files;
    private final ReplayCatalog catalog;
    private final MatchScanner scanner;
    private final ObjectMapper mapper;
    private final MatchRunStore store;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledThreadPoolExecutor heartbeat = new ScheduledThreadPoolExecutor(1);
    private volatile boolean closed;
    private volatile ActiveReview active;
    @org.springframework.beans.factory.annotation.Value("${replay.match.timeout-seconds:1800}")
    long timeoutSeconds = 1800;

    MatchReviews(ReplayFiles files, ReplayCatalog catalog, MatchScanner scanner, ObjectMapper mapper,
                 MatchRunStore store) {
        this.files = files;
        this.catalog = catalog;
        this.scanner = scanner;
        this.mapper = mapper;
        this.store = store;
        heartbeat.setRemoveOnCancelPolicy(true);
        executor.scheduleWithFixedDelay(this::poll, 300, 1000, TimeUnit.MILLISECONDS);
    }

    Status status(UUID id) throws IOException { return status(id, null); }

    Status status(UUID id, UUID run) throws IOException {
        var current = store.find(id, run);
        if (current != null) return current;
        if (run != null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到本录像的任务");
        return legacy(id);
    }

    Status legacy(UUID id) throws IOException {
        var path = files.directory().resolve(id + ".match.json");
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            var saved = mapper.readValue(path.toFile(), Status.class);
            if (id.equals(saved.replayId())) return saved;
        }
        return new Status(id, "IDLE", null, "", null);
    }

    Status cancel(UUID id, UUID run) {
        var current = store.find(id, run);
        if (current == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "没有运行中的任务");
        var stopped = store.stop(id, current.runId());
        var running = active;
        if (running != null && running.run().equals(stopped.runId())) running.interrupt();
        return stopped;
    }

    synchronized Status start(UUID id, TradeAgent.Context context, String focus) {
        if (closed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        files.require(id);
        long duration = catalog.durationMs(id);
        if (duration <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少录像时长。");
        return store.submit(new MatchRunStore.Input(id, context, focus), UUID.randomUUID());
    }

    private void poll() {
        if (closed) return;
        try {
            var lease = store.claim();
            if (lease != null) execute(lease);
        } catch (CancellationException ignored) {
            // Lost ownership or explicitly cancelled. Never change the new owner's state.
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(MatchReviews.class).warn("整局任务调度失败", failure);
        }
    }

    private void execute(MatchRunStore.Lease lease) {
        var input = lease.input();
        var id = input.replayId();
        var running = new ActiveReview(lease.run());
        active = running;
        var renewal = heartbeat.scheduleWithFixedDelay(() -> {
            if (!store.renew(lease)) running.interrupt();
        }, 4, 4, TimeUnit.SECONDS);
        var timeout = heartbeat.schedule(() -> {
            try { store.save(lease, "FAILED", null, "整局复盘超时，请稍后重新生成。"); }
            finally { running.interrupt(); }
        }, Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
        try {
            if (!store.renew(lease)) return;
            var result = scanner.scan(id, catalog.durationMs(id), input.context(), input.focus(),
                    new MatchCheckpoint(store, lease));
            if (!closed) store.save(lease, "DONE", result, "采样完成");
        } catch (CancellationException stopped) {
            throw stopped;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(MatchReviews.class).warn("整局任务失败 {}", lease.run(), failure);
            if (!closed) store.save(lease, "FAILED", null, "复盘中断，请重新开始。");
        } finally {
            running.detach();
            active = null;
            renewal.cancel(false);
            timeout.cancel(false);
        }
    }

    @PreDestroy synchronized void close() {
        closed = true;
        heartbeat.shutdownNow();
        executor.shutdownNow();
        try { executor.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
