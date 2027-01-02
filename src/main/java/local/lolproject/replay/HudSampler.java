package local.lolproject.replay;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import local.lolproject.replay.TradeReview.Evidence;
import local.lolproject.replay.vision.ReplayVision;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class HudSampler {
    private final ReplayFiles files;
    private final ReplayCatalog catalog;
    private final ReplayVision vision;
    private final String executable;
    private final boolean enabled;
    private final DecodeBudget budget;

    HudSampler(ReplayFiles files, ReplayCatalog catalog, ReplayVision vision, DecodeBudget budget,
               @Value("${replay.ffmpeg:}") String executable, @Value("${replay.match.adaptive:true}") boolean enabled) {
        this.budget = budget;
        this.files = files;
        this.catalog = catalog;
        this.vision = vision;
        this.executable = FfmpegFrameExtractor.resolveExecutable(executable);
        this.enabled = enabled;
    }

    List<Evidence> coarse(UUID id, long duration, Runnable checkpoint) throws InterruptedException {
        if (!enabled || duration <= 60000 || !catalog.playerHud(id)) return List.of();
        var frames = read(id, 0, duration, true, checkpoint);
        long previous = 0;
        for (var frame : frames) {
            if (frame.atMs() - previous > 10000) return List.of();
            previous = frame.atMs();
        }
        if (duration - previous > 10000 || frames.stream().noneMatch(f -> f.observation().fill() != null))
            return List.of();
        return frames;
    }

    List<Evidence> dense(UUID id, long start, long end, Runnable checkpoint) throws InterruptedException {
        return read(id, start, end, false, checkpoint);
    }

    private List<Evidence> read(UUID id, long start, long end, boolean keys, Runnable checkpoint)
            throws InterruptedException {
        try {
            var dir = Files.createTempDirectory(files.directory(), "hud-");
            try {
                int limit = keys ? 901 : 32;
                String filter = "crop=470:28:1124:1744";
                var args = new ArrayList<>(List.of(executable, "-nostdin", "-v", "error"));
                if (keys) args.addAll(List.of("-skip_frame", "nokey"));
                else {
                    args.addAll(List.of("-ss", BigDecimal.valueOf(start, 3).toPlainString(),
                            "-t", BigDecimal.valueOf(end - start, 3).toPlainString()));
                    filter = "select=isnan(prev_selected_t)+gte(t-prev_selected_t\\,0.36)," + filter;
                }
                args.addAll(List.of("-noautorotate", "-protocol_whitelist", "file,pipe", "-f", "mov",
                        "-i", files.require(id).toString(), "-map", "0:v:0", "-an", "-vf", filter,
                        "-fps_mode", "passthrough", "-enc_time_base", "1:1000", "-c:v", "png",
                        "-frame_pts", "1", "-frames:v", String.valueOf(limit), dir.resolve("%010d.png").toString()));
                try (var permit = budget.acquire(30, TimeUnit.SECONDS)) {
                    var process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                    try {
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(keys ? 90 : 20);
                        while (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                            checkpoint.run();
                            if (System.nanoTime() > deadline) return List.of();
                        }
                        if (process.exitValue() != 0) return List.of();
                    } finally {
                        if (process.isAlive()) process.destroyForcibly().onExit().join();
                    }
                }
                try (var paths = Files.list(dir)) {
                    var ordered = paths.sorted().toList();
                    if (ordered.size() >= limit) return List.of();
                    var frames = new ArrayList<Evidence>();
                    for (var path : ordered) {
                        if (Thread.interrupted()) throw new InterruptedException();
                        String name = path.getFileName().toString();
                        if (!name.matches("[0-9]{10}[.]png")) return List.of();
                        long ms = start + Long.parseLong(name.substring(0, 10));
                        var image = ImageIO.read(path.toFile());
                        if (image == null) return List.of();
                        if (ms < end) frames.add(new Evidence(ms, vision.playerStrip(image)));
                    }
                    return frames;
                }
            } finally {
                try (var paths = Files.list(dir)) {
                    for (var path : paths.toList()) Files.deleteIfExists(path);
                }
                Files.deleteIfExists(dir);
            }
        } catch (IOException unavailable) {
            return List.of();
        }
    }
}
