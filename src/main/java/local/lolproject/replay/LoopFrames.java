package local.lolproject.replay;

import java.io.IOException;
import java.util.*;
import local.lolproject.replay.video.VideoFrames;
import local.lolproject.replay.vision.PlayerField;
import local.lolproject.replay.vision.ReplayVision;
import org.springframework.stereotype.Component;

@Component
class LoopFrames {
    record Batch(DamageEvidence evidence, List<PlayerField.View> views) {}
    private final VideoFrames media;
    private final ReplayVision vision;

    LoopFrames(VideoFrames media, ReplayVision vision) {
        this.media = media;
        this.vision = vision;
    }

    static boolean eligible(TradeReview review) {
        var fill = review.before().observation().fill();
        long span = review.after().atMs() - review.before().atMs();
        return review.hasDrop() && fill != null && fill.width() == 470 && span > 1200 && span <= 1600;
    }

    Batch sample(UUID replay, TradeReview review) throws IOException, InterruptedException {
        if (!eligible(review)) throw new IllegalArgumentException();
        long start = review.before().atMs() + (review.after().atMs() - review.before().atMs() - 1200) / 2;
        var frames = new ArrayList<TradeReview.Evidence>();
        var views = new ArrayList<PlayerField.View>();
        for (int i = 0; i < 9; i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long time = start + i * 150L;
            var image = media.image(replay, time);
            frames.add(new TradeReview.Evidence(time, vision.inspect(image)));
            views.add(PlayerField.observe(image));
        }
        return new Batch(new DamageEvidence(frames), List.copyOf(views));
    }

    Optional<DamageAnalysis.Result> verify(Batch batch) {
        return PlayerTowerTrack.find(batch.views(), batch.evidence());
    }
}
