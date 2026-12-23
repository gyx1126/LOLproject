package local.lolproject.replay;

import local.lolproject.replay.TradeReview.HealthChange;
import local.lolproject.replay.vision.ReplayVision.Camera;
import local.lolproject.replay.vision.ReplayVision.Health;
import local.lolproject.replay.vision.ReplayVision.Observation;
import local.lolproject.replay.vision.ReplayVision.Wave;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class TradeReviewTests {
    @ParameterizedTest
    @CsvSource({
            "LOW, LOW, SAME_BAND",
            "MEDIUM, MEDIUM, SAME_BAND",
            "HIGH, HIGH, SAME_BAND",
            "LOW, MEDIUM, HIGHER_BAND",
            "LOW, HIGH, HIGHER_BAND",
            "MEDIUM, HIGH, HIGHER_BAND",
            "MEDIUM, LOW, LOWER_BAND",
            "HIGH, MEDIUM, LOWER_BAND",
            "HIGH, LOW, LOWER_BAND",
            "UNKNOWN, HIGH, UNKNOWN",
            "HIGH, UNKNOWN, UNKNOWN",
            "UNKNOWN, UNKNOWN, UNKNOWN"
    })
    void comparesOnlyKnownBandsAndRetainsEvidence(Health first, Health last, HealthChange expected) {
        var before = new TradeReview.Evidence(2000, new Observation(first, Wave.UNKNOWN, Camera.UPPER_LEFT));
        var after = new TradeReview.Evidence(2500, new Observation(last, Wave.RED_VISIBLE, Camera.UNKNOWN));

        assertThat(TradeReview.compare(before, after)).isEqualTo(new TradeReview(before, after, expected));
    }
}
