package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
class VideoMetadata {
    record Info(long durationMs, int width, int height) {}
    private static final Info UNKNOWN = new Info(0, 0, 0);
    private final ObjectMapper mapper;

    VideoMetadata(ObjectMapper mapper) { this.mapper = mapper; }

    Info inspect(Path path) {
        var exe = Path.of(".local-tools", "ffmpeg", "ffprobe.exe");
        Process p = null;
        try {
            p = new ProcessBuilder(Files.isRegularFile(exe) ? exe.toAbsolutePath().toString() : "ffprobe",
                    "-v", "error", "-protocol_whitelist", "file,pipe", "-f", "mov", "-select_streams", "v:0",
                    "-show_entries", "stream=width,height:format=duration", "-of", "json", path.toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(8, TimeUnit.SECONDS) || p.exitValue() != 0) return UNKNOWN;
            try (var in = p.getInputStream()) {
                var json = mapper.readTree(in);
                if (json == null) return UNKNOWN;
                var stream = json.path("streams").path(0);
                return new Info(Math.round(json.path("format").path("duration").asDouble() * 1000),
                        stream.path("width").asInt(), stream.path("height").asInt());
            }
        } catch (IOException e) {
            return UNKNOWN;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return UNKNOWN;
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }
}
