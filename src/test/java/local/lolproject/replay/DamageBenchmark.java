package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import local.lolproject.replay.vision.ReplayVision;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static local.lolproject.replay.DamageDataset.*;
import static org.mockito.Mockito.*;

class DamageBenchmark {
    record Window(String video, long startMs, TradeReview review, DamageAnalysis.Result result) {}
    private final List<Window> windows = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private final FfmpegFrameExtractor extractor = new FfmpegFrameExtractor("");
    private final LocalDamageModel model = spy(new LocalDamageModel(json, new LocalVisionChat(json)));

    @Test
    void replayLocalLabels() throws Exception {
        var modes = List.of("playerHud", "practice", "controls", "holdout").stream()
                .filter(Boolean::getBoolean).toList();
        if (modes.size() > 1) throw new IllegalArgumentException("一次只能选择一组评测");
        String mode = modes.isEmpty() ? "damage-set" : modes.getFirst();
        var root = Path.of("data", mode.equals("playerHud") ? "player" : mode);
        boolean listed = !modes.isEmpty();
        var videos = listed ? Files.readAllLines(root.resolve("videos.txt")) : List.<String>of();
        if (mode.equals("holdout")) {
            HoldoutVideos.check(Files.readAllLines(root.resolve("history.txt")), videos);
        }
        var samples = parse(Files.readAllLines(root.resolve("labels.csv")));
        for (var sample : samples) {
            if (listed != sample.video().startsWith("P")
                    || (listed && Integer.parseInt(sample.video().substring(1)) > videos.size())) {
                throw new IllegalArgumentException("录像编号与清单不符 " + sample.video());
            }
            if (mode.equals("controls") && sample.label() != Label.NONE) {
                throw new IllegalArgumentException("未受击对照只接受 NONE");
            }
        }
        var predictions = new ArrayList<Prediction>();
        long started = System.nanoTime();
        for (var sample : samples) {
            Path file = listed ? Path.of(videos.get(Integer.parseInt(sample.video().substring(1)) - 1))
                    : Path.of(System.getProperty("video" + sample.video()));
            var prediction = predict(file, sample);
            predictions.add(prediction);
            System.out.println(sample.video() + " " + sample.startMs() + " " + prediction.cause()
                    + " " + prediction.detail());
        }
        var metrics = measure(predictions);
        var checks = controls(predictions);
        System.out.println(checks);
        System.out.println(metrics.summary());
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        var output = System.getProperty("damage.output");
        var report = output == null ? root.resolve("report.json")
                : Files.createDirectories(Path.of(output)).resolve(mode + ".json");
        json.writerWithDefaultPrettyPrinter().writeValue(report.toFile(),
                Map.of("elapsedMs", elapsed, "controls", checks, "metrics", metrics, "summary", metrics.summary(), "predictions", predictions,
                        "windows", windows));
        org.junit.jupiter.api.Assertions.assertEquals(0, checks.falseAlarms(), "未受击对照出现误报");
    }

    private Prediction predict(Path file, Sample sample) throws Exception {
        long start = sample.startMs(), end = sample.endMs();
        // Substitute only the upload and job stores. All pixels and predictions come from the local pipeline.
        var files = mock(ReplayFiles.class);
        var jobs = mock(FrameJobs.class);
        var replay = UUID.randomUUID();
        var before = UUID.randomUUID();
        var after = UUID.randomUUID();
        when(files.require(replay)).thenReturn(file);
        when(jobs.result(before)).thenReturn(extractor.extract(file, start));
        when(jobs.result(after)).thenReturn(extractor.extract(file, end));
        var observations = new FrameObservations(jobs, new ReplayVision()::inspect);
        var review = TradeReview.compare(new TradeReview.Evidence(start, observations.inspect(before)),
                new TradeReview.Evidence(end, observations.inspect(after)));
        if (sample.label() == Label.NONE && (review.before().observation().fill() == null
                || review.after().observation().fill() == null)) {
            throw new IllegalStateException("未受击对照缺少可读血条 " + sample.video() + " " + start);
        }
        clearInvocations(model);
        var result = new DamageAnalysis(new VideoFrames(files, extractor), jobs, new ReplayVision(), model).analyze(replay, before, after, review);
        windows.add(new Window(sample.video(), start, review, result));
        if (review.hasDrop() &&
                ((result.times().size() != 5 && result.times().size() != 9) || result.detail().contains("补帧未完成")
                        || result.detail().contains("模型不可用") || result.detail().contains("已中断"))) {
            throw new IllegalStateException(result.detail());
        }
        boolean called = mockingDetails(model).getInvocations().stream()
                .anyMatch(call -> call.getMethod().getName().equals("classify"));
        return new Prediction(sample, result.cause(), result.detail(), called);
    }
}
