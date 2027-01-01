package local.lolproject.replay;

import java.awt.image.BufferedImage;
import java.util.*;
import org.junit.jupiter.api.Test;
import local.lolproject.replay.vision.*;
import local.lolproject.replay.vision.PracticeScene.Spot;
import local.lolproject.replay.vision.PlayerField.View;
import local.lolproject.replay.vision.ReplayVision.*;
import static org.junit.jupiter.api.Assertions.*;

class PlayerTowerTrackTests {
    private static final Spot ORIGIN = new Spot(420, -140);
    private final List<View> views = new ArrayList<>();
    private final List<TradeReview.Evidence> frames = new ArrayList<>();

    PlayerTowerTrackTests() {
        for (int i = 0; i < 9; i++) {
            int hp = i < 4 ? 470 : 376;
            frames.add(new TradeReview.Evidence(1000 + 175L * i, new Observation(
                    Health.HIGH, Wave.UNKNOWN, Camera.UNKNOWN, new HealthFill(hp, hp, 470))));
            int x = 320 - 120 * i;
            var bolts = i < 3 ? List.of(new Spot(x, -x / 3)) : List.<Spot>of();
            views.add(view(i < 4 ? 80 : 64, ORIGIN, bolts, false));
        }
    }

    private static View view(int hp, Spot origin, List<Spot> bolts, boolean crowded) {
        var bar = new OverheadBar(500, 250, new HealthFill(hp, hp, 80));
        return new View(new PracticeScene(bar, List.of(), bolts, List.of(), List.of(), false),
                new TowerLock(origin, crowded));
    }

    private Optional<DamageAnalysis.Result> find() {
        return PlayerTowerTrack.find(views, new DamageEvidence(frames));
    }

    @Test void threeApproachingShotsAndTwoBarsAgree() {
        var result = find().orElseThrow();
        assertEquals("疑似防御塔攻击", result.cause());
        assertEquals(1700L, result.contactMs());
        assertEquals(9, result.times().size());
    }

    @Test void rejectsWrongDirectionParallelShotsAndPersistentGlow() {
        for (var points : List.of(List.of(new Spot(200, 100)), List.of(new Spot(350, -115)),
                List.of(new Spot(200, -65), new Spot(90, -28)))) {
            views.set(1, view(80, ORIGIN, points, false));
            assertTrue(find().isEmpty());
        }
        views.set(1, view(80, ORIGIN, List.of(new Spot(200, -65)), false));
        views.set(3, view(80, ORIGIN, List.of(new Spot(10, -3)), false));
        assertTrue(find().isEmpty());
    }

    @Test void requiresTowerStabilityReadableTargetAndCorrectTimeScale() {
        var original = views.get(1);
        views.set(1, new View(original.scene(), new TowerLock(new Spot(620, -70), false)));
        assertTrue(find().isEmpty());
        views.set(1, new View(null, new TowerLock(null, true)));
        assertTrue(find().isEmpty());
        views.set(1, original);
        frames.set(1, new TradeReview.Evidence(1020, frames.get(1).observation()));
        assertTrue(find().isEmpty());
    }

    @Test void conflictingEvidenceVetoesAttribution() {
        for (var frame : List.of(view(80, ORIGIN, List.of(), false), view(64, ORIGIN, List.of(), true),
                view(64, ORIGIN, List.of(new Spot(30, 20)), false))) {
            views.set(4, frame);
            var result = find().orElseThrow();
            assertEquals("未知", result.cause());
            assertNull(result.contactMs());
        }
    }

    @Test void singleBarDropOrMultipleHudLossesCannotProveOneShot() {
        frames.set(3, new TradeReview.Evidence(1525, new Observation(Health.HIGH, Wave.UNKNOWN,
                Camera.UNKNOWN, new HealthFill(430, 430, 470))));
        assertTrue(find().isEmpty());
        frames.set(3, new TradeReview.Evidence(1525, new Observation(Health.UNKNOWN, Wave.UNKNOWN,
                Camera.UNKNOWN)));
        assertTrue(find().isEmpty());
    }

    @Test void distinguishesThinRayFromEnemyBarAndRejectsAmbiguousPillars() {
        var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var bar = views.getFirst().scene().bar();
        var pillars = List.of(new Spot(370, -140), new Spot(470, -140));
        var scene = new PracticeScene(bar, pillars, List.of(), List.of(), List.of(), true);
        for (int x = 620; x < 680; x++) image.setRGB(x, 200, 0xcb3322);
        assertEquals(new TowerLock(ORIGIN, false), TowerLock.inspect(image, scene));
        for (int x = 620; x < 680; x++) {
            image.setRGB(x, 201, 0xcb3322);
            image.setRGB(x, 202, 0xcb3322);
        }
        assertTrue(TowerLock.inspect(image, scene).crowded());
        var multiple = new PracticeScene(bar, List.of(pillars.getFirst(), pillars.getLast(), new Spot(480, -140)),
                List.of(), List.of(), List.of(), false);
        assertEquals(new TowerLock(null, true), TowerLock.inspect(image, multiple));
    }
}
