package local.lolproject.replay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import local.lolproject.replay.vision.PracticeScene;
import local.lolproject.replay.vision.ReplayVision;

final class MinionRefinement {
    record Sample(ReplayVision.Observation observation, PracticeScene scene) {}
    interface Reader { Sample at(long time) throws IOException; }

    private MinionRefinement() {}

    static DamageAnalysis.Result analyze(List<PracticeScene> scenes, DamageEvidence evidence, Reader reader)
            throws IOException {
        var original = MinionSequence.classify(scenes, evidence);
        if (original.contactMs() != null || !MinionSequence.eligible(scenes, evidence)) return original;
        // Keep both endpoints. A partial track only selects frames, never proves a hit.
        for (int i = 3; i < 8; i++) {
            if (!approaching(scenes.get(i-1), scenes.get(i))) continue;
            int hit = MinionSequence.lossAfter(evidence, i);
            int follow = i + 2;
            if (hit < 0 && (follow >= 8 || !evidence.frames().get(i).observation().fill()
                    .fellTo(evidence.frames().get(follow + 1).observation().fill()))) continue;
            var frames = new ArrayList<>(evidence.frames());
            var shifted = new ArrayList<>(scenes);
            long offset = (frames.get(i).atMs() - frames.get(i-1).atMs()) / 4;
            // If the original loss straddles the cutoff, sample the last confirmation
            // at the same offset. The final test still requires loss within two steps.
            for (int k : hit < 0 ? new int[]{i-2, i-1, i, follow} : new int[]{i-2, i-1, i}) {
                long time = frames.get(k).atMs() + offset;
                var sample = reader.at(time);
                frames.set(k, new TradeReview.Evidence(time, sample.observation()));
                shifted.set(k, sample.scene());
            }
            return MinionSequence.classify(shifted, new DamageEvidence(frames), i);
        }
        return original;
    }

    private static boolean approaching(PracticeScene before, PracticeScene after) {
        for (var a : before.darts()) {
            for (var b : after.darts()) {
                double step = a.radius() - b.radius();
                if (step >= 25 && step <= 85 && b.radius() <= 105 && a.aligned(b, 20)) return true;
            }
        }
        return false;
    }
}
