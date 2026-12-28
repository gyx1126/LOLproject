package local.lolproject.replay;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.OverheadBar;
import local.lolproject.replay.vision.PracticeScene;
import local.lolproject.replay.vision.PracticeScene.Spot;
import local.lolproject.replay.vision.ReplayVision;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PracticeDamageTests {
    private final ReplayVision vision = new ReplayVision();
    private final OverheadBar bar = new OverheadBar(650, 310, new HealthFill(60, 60, 80));

    @Test
    void requiresAUniqueYellowBarWithAResourceStrip() {
        var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(Color.YELLOW);
            g.fillRect(420, 200, 55, 7);
            assertThat(vision.inspect(image).fill()).isNull();
            g.setColor(new Color(40, 155, 220));
            g.fillRect(420, 210, 79, 2);
            var observation = vision.inspect(image);
            assertThat(observation.fill()).isEqualTo(new HealthFill(55, 55, 80));
            assertThat(observation.camera()).isEqualTo(ReplayVision.Camera.UNKNOWN);
            g.copyArea(410, 190, 120, 40, 220, 10);
            assertThat(OverheadBar.find(image)).isNull();
        } finally {
            g.dispose();
        }
    }

    private DamageEvidence evidence(int dropAt) {
        var frames = new ArrayList<TradeReview.Evidence>();
        for (int i = 0; i < 9; i++) {
            int hp = i < dropAt ? 60 : 46;
            var reading = new OverheadBar(650, 310, new HealthFill(hp, hp, 80));
            frames.add(new TradeReview.Evidence(i * 100L, vision.croppedObservation(reading)));
        }
        return new DamageEvidence(frames);
    }

    private PracticeScene tower(int range) {
        return new PracticeScene(bar, List.of(new Spot(320, -160)),
                range == 0 ? List.of() : List.of(new Spot(range, -range / 2)), List.of(), List.of(), false);
    }

    @Test
    void followsBoltToPlayerAndRequiresDisappearanceBeforeAttribution() {
        var scenes = new ArrayList<>(Collections.nCopies(9, tower(0)));
        scenes.set(1, tower(230));
        scenes.set(2, tower(145));
        scenes.set(3, tower(50));
        var hit = PracticeDamage.classify(scenes, evidence(5));
        assertThat(hit.cause()).isEqualTo("疑似防御塔攻击");
        assertThat(hit.contactMs()).isEqualTo(300);
        assertThat(PracticeDamage.classify(scenes, evidence(10)).cause()).isEqualTo("未知");
        scenes.set(4, tower(70));
        assertThat(PracticeDamage.classify(scenes, evidence(5)).cause()).isEqualTo("未知");
        scenes.set(4, null);
        assertThat(PracticeDamage.classify(scenes, evidence(5)).cause()).isEqualTo("未知");
    }

    @Test
    void requiresIncomingDartAndRejectsNearbyEnemy() {
        var units = List.of(new Spot(215, 10), new Spot(200, 40));
        var basic = new PracticeScene(bar, List.of(), List.of(), units, List.of(), false);
        var scenes = new ArrayList<>(Collections.nCopies(9, basic));
        assertThat(PracticeDamage.classify(scenes, evidence(5)).cause()).isEqualTo("未知");
        scenes.set(2, new PracticeScene(bar, List.of(), List.of(), units, List.of(new Spot(130, 10)), false));
        scenes.set(3, new PracticeScene(bar, List.of(), List.of(), units, List.of(new Spot(50, 0)), false));
        assertThat(PracticeDamage.classify(scenes, evidence(5)).cause()).isEqualTo("疑似小兵攻击");
        scenes.set(4, new PracticeScene(bar, List.of(), List.of(), units, List.of(), true));
        assertThat(PracticeDamage.classify(scenes, evidence(5)).cause()).isEqualTo("未知");
    }
}
