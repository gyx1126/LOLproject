package local.lolproject.replay;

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
    private final LocalDamageModel model = spy(new LocalDamageModel(json));

    @Test
    void replayLocalLabels() throws Exception {
        boolean player = Boolean.getBoolean("playerHud");
        boolean practice = player || Boolean.getBoolean("practice");
        var root = Path.of("data", player ? "player" : practice ? "practice" : "damage-set");
        var videos = practice ? Files.readAllLines(root.resolve("videos.txt")) : List.<String>of();
        var samples = parse(Files.readAllLines(root.resolve("labels.csv")));
        var predictions = new ArrayList<Prediction>();
        for (var sample : samples) {
            Path file = practice ? Path.of(videos.get(Integer.parseInt(sample.video().substring(1)) - 1))
                    : Path.of(System.getProperty("video" + sample.video()));
            var prediction = predict(file, sample);
            predictions.add(prediction);
            System.out.println(sample.video() + " " + sample.startMs() + " " + prediction.cause()
                    + " " + prediction.detail());
        }
        var metrics = measure(predictions);
        System.out.println(metrics.summary());
        json.writerWithDefaultPrettyPrinter().writeValue(root.resolve("report.json").toFile(),
                Map.of("metrics", metrics, "summary", metrics.summary(), "predictions", predictions,
                        "windows", windows));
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
        var observations = new FrameObservations(jobs);
        var review = TradeReview.compare(new TradeReview.Evidence(start, observations.inspect(before)),
                new TradeReview.Evidence(end, observations.inspect(after)));
        clearInvocations(model);
        var result = new DamageAnalysis(files, jobs, extractor, model).analyze(replay, before, after, review);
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
