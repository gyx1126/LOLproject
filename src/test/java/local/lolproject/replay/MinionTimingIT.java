package local.lolproject.replay;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import javax.imageio.ImageIO;
import local.lolproject.replay.vision.PlayerField;
import local.lolproject.replay.vision.PracticeScene;
import local.lolproject.replay.vision.ReplayVision;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.DamageDataset.*;

/** Opt-in local regression, without model fallback. Shifted views are paired observations. */
class MinionTimingIT {
    record Frame(TradeReview.Evidence evidence, PracticeScene scene) {}
    private final FfmpegFrameExtractor extractor = new FfmpegFrameExtractor("");
    private final ReplayVision vision = new ReplayVision();

    @Test void compareSamplingOffsets() throws Exception {
        check("player", "P7", Label.MINION);
        check("controls", "P3", Label.NONE);
    }

    private void check(String group, String video, Label label) throws Exception {
        Path dir = Path.of("data", group);
        Path path = Path.of(Files.readAllLines(dir.resolve("videos.txt")).get(Integer.parseInt(video.substring(1)) - 1));
        var samples = parse(Files.readAllLines(dir.resolve("labels.csv"))).stream()
                .filter(s -> s.video().equals(video) && s.label() == label).toList();
        assertEquals(3, samples.size());
        var cache = new HashMap<Long, Frame>();
        int baseline = 0;
        for (var sample : samples) {
            long span = sample.endMs() - sample.startMs();
            assertTrue(span >= 1200 && span <= 1600);
            for (int offset : List.of(-50, 0, 50)) {
                long start = sample.startMs() + offset;
                assertTrue(start < sample.hitMs() && sample.hitMs() < start + span);
                var evidence = new ArrayList<TradeReview.Evidence>();
                var scenes = new ArrayList<PracticeScene>();
                for (int i = 0; i <= 8; i++) {
                    long time = start + span * i / 8;
                    if (!cache.containsKey(time)) {
                        var image = ImageIO.read(new ByteArrayInputStream(extractor.extract(path, time)));
                        assertEquals(2880, image.getWidth());
                        assertEquals(1800, image.getHeight());
                        cache.put(time, new Frame(new TradeReview.Evidence(time, vision.inspect(image)), PlayerField.inspect(image)));
                    }
                    evidence.add(cache.get(time).evidence());
                    scenes.add(cache.get(time).scene());
                }
                var sequence = new DamageEvidence(evidence);
                var review = TradeReview.compare(evidence.getFirst(), evidence.getLast());
                var original = MinionSequence.classify(scenes, sequence);
                var added = new ArrayList<Long>();
                long begin = System.nanoTime();
                var result = MinionRefinement.analyze(scenes, sequence, time -> {
                    added.add(time);
                    var image = ImageIO.read(new ByteArrayInputStream(extractor.extract(path, time)));
                    return new MinionRefinement.Sample(vision.inspect(image), PlayerField.inspect(image));
                });
                System.out.printf("REFINE %s %d %+d old=%s new=%s extra=%s ms=%d%n", video, sample.startMs(),
                        offset, original.contactMs(), result.contactMs(), added, (System.nanoTime()-begin)/1000000);
                assertTrue(added.size() <= 4);
                if (original.contactMs() != null) assertEquals(original, result);
                if (video.equals("P7") && sample.startMs() == 8400) assertNotNull(result.contactMs());
                boolean detected = review.hasDrop() && "疑似小兵攻击".equals(result.cause());
                System.out.printf("TIMING %s %d %+d drop=%b repeated=%b missing=%d minion=%b contact=%s%n",
                        video, sample.startMs(), offset, review.hasDrop(), MinionSequence.repeated(sequence),
                        scenes.stream().filter(java.util.Objects::isNull).count(), detected, result.contactMs());
                if (label == Label.NONE) {
                    assertNotNull(evidence.getFirst().observation().fill());
                    assertNotNull(evidence.getLast().observation().fill());
                    assertFalse(detected);
                }
                if (offset == 0 && detected) baseline++;
            }
        }
        if (label == Label.MINION) assertTrue(baseline >= 1, "原始窗口未识别出任何小兵攻击");
    }
}
