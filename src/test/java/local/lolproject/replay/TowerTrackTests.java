package local.lolproject.replay;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;

import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.ReplayVision;
import local.lolproject.replay.vision.TowerScene;
import local.lolproject.replay.vision.TowerScene.Point;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TowerTrackTests {
    private final Point target = new Point(400, 300);
    private final Point tower = new Point(800, 100);
    private final TowerScene gone = scene(null);
    private final TowerScene launch = scene(new Point(720, 140));
    private final TowerScene approach = scene(new Point(560, 220));
    private final TowerScene contact = scene(new Point(430, 285));
    private final DamageEvidence drop = evidence(52, 52, 52, 52, 39);

    private TowerScene scene(Point shot) {
        return new TowerScene(target, tower, shot, false);
    }

    private DamageEvidence evidence(int... lengths) {
        var frames = new java.util.ArrayList<TradeReview.Evidence>();
        for (int n : lengths) {
            var observation = new ReplayVision.Observation(ReplayVision.Health.UNKNOWN,
                    ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN, new HealthFill(n, n, 64));
            frames.add(new TradeReview.Evidence(frames.size() * 200L, observation));
        }
        return new DamageEvidence(frames);
    }

    @Test
    void refinesContactWithoutChangingTheFiveReviewFrames() throws IOException {
        var hit = TowerTrack.find(List.of(gone, launch, approach, gone, gone), drop, time -> {
            assertThat(time).isEqualTo(500);
            return contact;
        }).orElseThrow();
        assertThat(hit).isEqualTo(new TowerTrack.Hit(500, 4));
        var result = drop.result("疑似防御塔攻击", "回看", hit.contactMs());
        assertThat(result.contactMs()).isEqualTo(500);
        assertThat(result.times()).containsExactly(0L, 200L, 400L, 600L, 800L);
        assertThat(TowerTrack.find(List.of(gone, launch, contact, gone, gone), drop,
                time -> approach)).contains(new TowerTrack.Hit(400, 4));
    }

    @Test
    void abstainsForOtherTrajectoriesAmbiguousTargetsAndMissingContact() throws IOException {
        var noTower = new TowerScene(target, null, launch.shot(), false);
        var ambiguous = new TowerScene(target, tower, null, true);
        var lost = new TowerScene(null, tower, null, false);
        for (var scenes : List.of(
                List.of(noTower, approach, contact, gone, gone),
                List.of(launch, approach, contact, ambiguous, gone),
                List.of(launch, approach, contact, gone, lost),
                List.of(launch, scene(new Point(545, 350)), contact, gone, gone),
                List.of(launch, approach, launch, contact, gone),
                List.of(launch, gone, contact, gone, gone),
                List.of(gone, gone, launch, approach, contact),
                List.of(gone, launch, approach, gone, gone))) {
            assertThat(TowerTrack.find(scenes, drop, time -> gone)).isEmpty();
        }
    }

    @Test
    void rejectsHealingEarlyAndMultipleDrops() throws IOException {
        var scenes = List.of(launch, approach, contact, gone, gone);
        for (var sequence : List.of(evidence(40, 41, 42, 45, 46), evidence(50, 40, 40, 40, 40),
                evidence(60, 60, 50, 50, 40))) {
            assertThat(TowerTrack.find(scenes, sequence, time -> gone)).isEmpty();
        }
    }

    @Test
    void neverTreatsPlayerHudAsSpectatorGeometry() {
        var player = new BufferedImage(2880, 1800, BufferedImage.TYPE_INT_RGB);
        var scene = TowerScene.inspect(player, new HealthFill(315, 318, 470));
        assertThat(scene.ambiguous()).isTrue();
        assertThat(scene.tower()).isNull();
    }

    @Test
    void detectsComponentsAndRejectsDuplicateShotsOrBars() {
        var image = new BufferedImage(1152, 720, BufferedImage.TYPE_INT_RGB);
        var fill = new HealthFill(40, 40, 64);
        var g = image.createGraphics();
        try {
            g.setColor(new Color(50, 165, 230));
            g.fillRect(350, 200, 40, 4);
            g.setColor(new Color(80, 30, 130));
            g.fillRect(680, 180, 20, 55);
            g.fillRect(750, 180, 20, 55);
            g.setColor(new Color(245, 60, 155));
            g.fillRect(550, 150, 30, 20);
            var scene = TowerScene.inspect(image, fill);
            assertThat(scene.target()).isNotNull();
            assertThat(scene.shot()).isEqualTo(new Point(564, 159));
            assertThat(scene.tower()).isEqualTo(new Point(724, 52));
            g.fillRect(620, 330, 30, 20);
            assertThat(TowerScene.inspect(image, fill).ambiguous()).isTrue();
            g.setColor(new Color(50, 165, 230));
            g.fillRect(600, 270, 40, 4);
            assertThat(TowerScene.inspect(image, fill).target()).isNull();
            assertThat(TowerScene.inspect(image, null).target()).isNull();
        } finally {
            g.dispose();
        }
    }
}
