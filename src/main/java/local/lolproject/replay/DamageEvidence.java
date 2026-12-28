package local.lolproject.replay;

import java.util.List;

import local.lolproject.replay.vision.ReplayVision.Health;

record DamageEvidence(List<TradeReview.Evidence> frames) {
    DamageEvidence {
        frames = List.copyOf(frames);
    }

    boolean dropsAt(int index) {
        return index > 0 && index < frames.size()
                && TradeReview.compare(frames.get(index - 1), frames.get(index)).hasDrop();
    }

    boolean hasDrop() {
        for (int index = 1; index < frames.size(); index++) {
            if (dropsAt(index)) return true;
        }
        return false;
    }

    DamageAnalysis.Result result(String cause, String detail) {
        return result(cause, detail, null);
    }

    DamageAnalysis.Result result(String cause, String detail, Long contactMs) {
        List<Long> times = frames.stream().map(TradeReview.Evidence::atMs).toList();
        List<Health> health = frames.stream().map(frame -> frame.observation().health()).toList();
        var fills = frames.stream().map(frame -> frame.observation().fill()).toList();
        return new DamageAnalysis.Result(cause, detail, times, health, fills, contactMs);
    }
}
