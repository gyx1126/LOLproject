package local.lolproject.replay;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class FfmpegProcess {
    private final String executable;

    FfmpegProcess(String executable) { this.executable = executable; }

    byte[] render(Path replay, long startMs, String filter) throws IOException {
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

    ResponseStatusException unreadableFrame() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该录像时间没有可提取的画面。");
    }
}
