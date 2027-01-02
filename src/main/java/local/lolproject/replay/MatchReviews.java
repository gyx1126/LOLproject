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
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), Thread.ofPlatform().name("match-review").factory());
    private boolean closed;

    MatchReviews(ReplayFiles files, ReplayCatalog catalog, MatchScanner scanner, ObjectMapper mapper,
                 MatchRunStore store) {
        this.files = files;
        this.catalog = catalog;
        this.scanner = scanner;
        this.mapper = mapper;
        this.store = store;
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
        return store.stop(id, current.runId());
    }

    synchronized Status start(UUID id, TradeAgent.Context context, String focus) {
        if (closed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        files.require(id);
        long duration = catalog.durationMs(id);
        if (duration <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少录像时长。");
        UUID run = UUID.randomUUID();
        var status = store.submit(new MatchRunStore.Input(id, context, focus), run,
                executor.getQueue().remainingCapacity() > 0, executor.getActiveCount() == 0 && executor.getQueue().isEmpty());
        if (run.equals(status.runId())) {
            try { executor.execute(() -> execute(id, run, duration, context, focus)); }
            catch (RejectedExecutionException rejected) {
                store.save(run, "FAILED", null, "派发失败，请重试。");
                throw rejected;
            }
        }
        return status;
    }

    private void execute(UUID id, UUID run, long duration, TradeAgent.Context context, String focus) {
        try {
            if (!store.save(run, "RUNNING", null, "正在准备整局复盘…")) return;
            var result = scanner.scan(id, duration, context, focus, p -> {
                // Avoid writing hundreds of updates during the in-memory keyframe pass.
                if (p.sampled() < p.total() && p.total() > 121 && p.sampled() % 20 != 0) return;
                if (!store.save(run, "RUNNING", p, "")) throw new CancellationException();
            });
            store.save(run, "DONE", result, "采样完成");
        } catch (CancellationException stopped) {
            // The cancelling request has already committed the terminal state.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(id, run);
        } catch (IOException | RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(MatchReviews.class).warn("Match review failed for {}", run, failure);
            fail(id, run);
        }
    }

    private void fail(UUID id, UUID run) {
        var current = store.find(id, run);
        if (current != null) store.save(run, "FAILED", current.progress(), "复盘中断，请重新开始。");
    }

    @PreDestroy synchronized void close() {
        closed = true;
        store.interruptAll();
        executor.shutdownNow();
        try { executor.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
