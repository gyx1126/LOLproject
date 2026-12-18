package local.lolproject.replay;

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
        Path output = Files.createTempFile(replay.getParent(), "frame-", ".png");
        try {
            int exitCode = render(replay, startMs, filter, output);
            if (exitCode == 0 && startMs == 0 && Files.size(output) == 0) {
                // A video track can start slightly after the container timeline does.
                exitCode = render(replay, 0, "null", output);
            }
            if (exitCode != 0 || Files.size(output) == 0) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该录像时间没有可提取的画面。");
            }
            return Files.readAllBytes(output);
        } finally {
            Files.deleteIfExists(output);
        }
    }

    private int render(Path replay, long startMs, String filter, Path output) {
        Process process = null;
        try {
            try {
                process = new ProcessBuilder(executable, "-nostdin", "-v", "error",
                        "-ss", BigDecimal.valueOf(startMs, 3).toPlainString(),
                        "-protocol_whitelist", "file,pipe", "-f", "mov", "-i", replay.toString(),
                        "-map", "0:v:0", "-vf", filter, "-frames:v", "1",
                        "-c:v", "png", "-f", "image2pipe", "pipe:1")
                        .redirectOutput(output.toFile())
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
            } catch (IOException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法启动本机 FFmpeg，请检查安装。", unavailable);
            }
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "抽帧超时，请重试。");
            }
            return process.exitValue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "抽帧任务已中断。", interrupted);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                process.onExit().join();
            }
        }
    }
}
