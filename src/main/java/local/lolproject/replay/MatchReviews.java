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

@Service
class MatchReviews {
    record Status(UUID replayId, String state, MatchScanner.Progress progress, String message) {}
    private final ReplayFiles files;
    private final ReplayCatalog catalog;
    private final MatchScanner scanner;
    private final ObjectMapper mapper;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("match-review").factory());
    private volatile Status latest;
    private boolean busy;
    private volatile boolean stopping;

    synchronized Status cancel(UUID id) {
        if (!busy || !latest.replayId().equals(id))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "本录像没有正在运行的任务。");
        stopping = true;
        return latest;
    }

    MatchReviews(ReplayFiles files, ReplayCatalog catalog, MatchScanner scanner, ObjectMapper mapper) {
        this.files = files;
        this.catalog = catalog;
        this.scanner = scanner;
        this.mapper = mapper;
    }

    private Path path(UUID id) {
        return files.directory().resolve(id + ".match.json");
    }

    Status status(UUID id) throws IOException {
        var current = latest;
        if (current != null && id.equals(current.replayId())) return current;
        var path = path(id);
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            var saved = mapper.readValue(path.toFile(), Status.class);
            if (id.equals(saved.replayId())) return saved;
        }
        return new Status(id, "IDLE", null, "");
    }

    synchronized Status start(UUID id, TradeAgent.Context context, String focus) {
        if (busy) {
            if (latest.replayId().equals(id)) return latest;
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "另一段录像正在生成整局报告。");
        }
        files.require(id);
        long duration = catalog.durationMs(id);
        if (duration <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少录像时长。");
        stopping = false;
        busy = true;
        latest = new Status(id, "RUNNING", null, "正在准备整局复盘…");
        executor.execute(() -> run(id, duration, context, focus));
        return latest;
    }

    private void run(UUID id, long duration, TradeAgent.Context context, String focus) {
        try {
            var progress = scanner.scan(id, duration, context, focus,
                    p -> {
                        latest = new Status(id, "RUNNING", p, "");
                        if (stopping) throw new CancellationException();
                    });
            var done = new Status(id, "DONE", progress, "采样完成");
            var temp = Files.createTempFile(files.directory(), "match-", ".tmp");
            try {
                mapper.writeValue(temp.toFile(), done);
                Files.move(temp, path(id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
            latest = done;
        } catch (CancellationException stopped) {
            latest = new Status(id, "STOPPED", latest.progress(), "已停止，已完成的片段报告仍可查看。");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            latest = new Status(id, "FAILED", latest.progress(), "复盘中断，请重新开始。");
        } catch (IOException | RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(MatchReviews.class).warn("Match review failed for {}", id, failure);
            latest = new Status(id, "FAILED", latest.progress(), "复盘未完成，请检查抽帧队列和本地存储后重试。");
        } finally {
            synchronized (this) { busy = false; }
        }
    }

    @PreDestroy void close() { executor.shutdownNow(); }
}
