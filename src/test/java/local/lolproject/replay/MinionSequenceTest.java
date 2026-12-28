package local.lolproject.replay;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import local.lolproject.replay.vision.*;
import local.lolproject.replay.vision.PracticeScene.Spot;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MinionSequenceTest {
    private DamageEvidence evidence(int... lengths) {
        return new DamageEvidence(IntStream.range(0, lengths.length).mapToObj(i ->
                new TradeReview.Evidence(200L * i, new ReplayVision.Observation(
                        ReplayVision.Health.MEDIUM, ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN,
                        lengths[i] == 0 ? null : new HealthFill(lengths[i], lengths[i], 470)))).toList());
    }

    private PracticeScene scene(int x, boolean enemy) {
        return new PracticeScene(new OverheadBar(500, 200, new HealthFill(40, 40, 80)),
                List.of(), List.of(), List.of(new Spot(210, 0), new Spot(180, 30)),
                x == 0 ? List.of() : List.of(new Spot(x, 0)), enemy);
    }

    private final DamageEvidence gradual = evidence(260,259,258,257,256,255,253,252,251);
    private final List<PracticeScene> scenes = new ArrayList<>(IntStream.of(0,0,160,110,60,0,0,0,0)
            .mapToObj(x -> scene(x, false)).toList());

    @Test void tinyDropsAccumulateAndTimingUsesActualEvidence() {
        assertFalse(gradual.hasDrop());
        var result = MinionSequence.classify(scenes, gradual);
        assertEquals("疑似小兵攻击", result.cause());
        assertEquals(1200L, result.contactMs());
    }

    @Test void jitterHealingMissingFramesAndSingleLossAreNotRepeatedHits() {
        assertFalse(MinionSequence.repeated(evidence(260,258,260,258,260,258,260,258,260)));
        assertFalse(MinionSequence.repeated(evidence(260,255,251,259,258,257,256,255,250)));
        assertFalse(MinionSequence.repeated(evidence(260,259,258,0,256,255,253,252,251)));
        assertFalse(MinionSequence.repeated(evidence(260,260,260,240,240,240,240,240,240)));
    }

    @Test void requireTrackAndExcludeCompetitors() {
        for (var other : new PracticeScene[]{null, scene(110,true), scene(160,false), scene(0,false),
                new PracticeScene(scenes.get(3).bar(), List.of(new Spot(300,0)), List.of(),
                        scenes.get(3).minions(), scenes.get(3).darts(), false)}) {
            scenes.set(3, other);
            assertEquals("未知", MinionSequence.classify(scenes, gradual).cause());
        }
    }

    @Test void unrelatedEarlierDamageIsNotAHit() {
        var early = evidence(260,255,250,245,245,245,245,245,245);
        assertTrue(MinionSequence.repeated(early));
        assertNull(MinionSequence.classify(scenes, early).contactMs());
    }
}
