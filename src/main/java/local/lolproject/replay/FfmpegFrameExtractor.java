package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class FfmpegFrameExtractor implements VideoFrames.Decoder {
    private static final long LOOK_BACK_MS = 500;
    private static final Path PORTABLE_FFMPEG = Path.of(".local-tools", "ffmpeg", "ffmpeg.exe");

    private final FfmpegProcess process;
    private final Semaphore slot;

    FfmpegFrameExtractor(String configuredExecutable) {
        this(configuredExecutable, new RabbitSettings(false, 5672, "lol.frames", 1, 1));
    }

    @org.springframework.beans.factory.annotation.Autowired
    FfmpegFrameExtractor(@Value("${replay.ffmpeg:}") String configuredExecutable, RabbitSettings settings) {
        slot = new Semaphore(settings.enabled() ? settings.consumers() : 1, true);
        process = new FfmpegProcess(resolveExecutable(configuredExecutable));
    }

    static String resolveExecutable(String configuredExecutable) {
        if (!configuredExecutable.isBlank()) {
            return configuredExecutable;
        }
        return Files.isRegularFile(PORTABLE_FFMPEG) ? PORTABLE_FFMPEG.toAbsolutePath().toString() : "ffmpeg";
    }

    public byte[] extract(Path replay, long atMs) throws IOException {
        return extract(replay, atMs, 0);
    }

    public byte[] extractQueued(Path replay, long atMs) throws IOException {
        return extract(replay, atMs, 30);
    }

    private byte[] extract(Path replay, long atMs, int waitSeconds) throws IOException {
        boolean acquired;
        try {
            acquired = slot.tryAcquire(waitSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "抽帧任务已中断。", interrupted);
        }
        if (!acquired) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "正在抽帧，请稍后重试。");
        }
        try {
            return decode(replay, atMs);
        } finally {
            slot.release();
        }
    }

    private byte[] decode(Path replay, long atMs) throws IOException {
        long startMs = Math.max(0, atMs - LOOK_BACK_MS);
        // Keep the frame displayed at the requested time, including a frame that starts there.
        String inclusiveEnd = BigDecimal.valueOf((atMs - startMs) * 1000 + 1, 6).toPlainString();
        String filter = "settb=1/1000000,trim=end=" + inclusiveEnd + ",reverse";
        byte[] png = process.render(replay, startMs, filter);
        if (startMs == 0 && png.length == 0) {
            // A video track can start slightly after the container timeline does.
            png = process.render(replay, 0, "null");
        }
        if (png.length == 0) {
            throw process.unreadableFrame();
        }
        return png;
    }
}
