package local.lolproject.replay;

import local.lolproject.replay.vision.ReplayVision.Health;
import local.lolproject.replay.vision.ReplayVision.Observation;

record TradeReview(Evidence before, Evidence after, HealthChange healthChange) {
    static TradeReview compare(Evidence before, Evidence after) {
        return new TradeReview(before, after, compareHealth(before.observation().health(), after.observation().health()));
    }

    private static HealthChange compareHealth(Health before, Health after) {
        if (before == Health.UNKNOWN || after == Health.UNKNOWN) {
            return HealthChange.UNKNOWN;
        }
        if (before == after) {
            return HealthChange.SAME_BAND;
        }
        return switch (before) {
            case HIGH -> HealthChange.LOWER_BAND;
            case LOW -> HealthChange.HIGHER_BAND;
            case MEDIUM -> after == Health.HIGH ? HealthChange.HIGHER_BAND : HealthChange.LOWER_BAND;
            case UNKNOWN -> HealthChange.UNKNOWN;
        };
    }

    record Evidence(long atMs, Observation observation) {}

    enum HealthChange { LOWER_BAND, HIGHER_BAND, SAME_BAND, UNKNOWN }
}
