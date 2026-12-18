package local.lolproject.replay;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class FfmpegFrameExtractor {
    private static final long LOOK_BACK_MS = 500;
    private static final Path PORTABLE_FFMPEG = Path.of(".local-tools", "ffmpeg", "ffmpeg.exe");

    private final String executable;
    private final Semaphore slot = new Semaphore(1, true);

    FfmpegFrameExtractor(@Value("${replay.ffmpeg:}") String configuredExecutable) {
        executable = resolveExecutable(configuredExecutable);
    }

    static String resolveExecutable(String configuredExecutable) {
        if (!configuredExecutable.isBlank()) {
            return configuredExecutable;
        }
        return Files.isRegularFile(PORTABLE_FFMPEG) ? PORTABLE_FFMPEG.toAbsolutePath().toString() : "ffmpeg";
    }

    byte[] extract(Path replay, long atMs) throws IOException {
        return extract(replay, atMs, 0);
    }

    byte[] extractQueued(Path replay, long atMs) throws IOException {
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
        byte[] png = render(replay, startMs, filter);
        if (startMs == 0 && png.length == 0) {
            // A video track can start slightly after the container timeline does.
            png = render(replay, 0, "null");
        }
        if (png.length == 0) {
            throw unreadableFrame();
        }
        return png;
    }

    private byte[] render(Path replay, long startMs, String filter) throws IOException {
        Process process;
        try {
            process = new ProcessBuilder(executable, "-nostdin", "-v", "error",
                    "-ss", BigDecimal.valueOf(startMs, 3).toPlainString(),
                    "-protocol_whitelist", "file,pipe", "-f", "mov", "-i", replay.toString(),
                    "-map", "0:v:0", "-vf", filter, "-frames:v", "1",
                    "-c:v", "png", "-f", "image2pipe", "pipe:1")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法启动本机 FFmpeg，请检查安装。", unavailable);
        }
        FutureTask<byte[]> output = new FutureTask<>(() -> {
            try (InputStream stream = process.getInputStream()) {
                return stream.readAllBytes();
            }
        });
        // Drain stdout while FFmpeg is running so a full pipe cannot block the decoder.
        Thread.ofVirtual().name("frame-png-reader").start(output);
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "抽帧超时，请重试。");
            }
            if (process.exitValue() != 0) {
                throw unreadableFrame();
            }
            return output.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "读取抽帧结果超时，请重试。", timeout);
        } catch (ExecutionException failure) {
            throw new IOException("无法读取抽帧结果。", failure.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "抽帧任务已中断。", interrupted);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.onExit().join();
            }
            output.cancel(true);
        }
    }

    private ResponseStatusException unreadableFrame() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该录像时间没有可提取的画面。");
    }
}
