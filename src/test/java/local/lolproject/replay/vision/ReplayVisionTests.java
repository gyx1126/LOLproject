package local.lolproject.replay.vision;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReplayVisionTests {
    private final ReplayVision vision = new ReplayVision();

    @Test
    void readsPlayerHudAndKeepsObscuredFieldsIndependent() {
        var image = new BufferedImage(2880, 1800, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(Color.GREEN);
            g.fillRect(1124, 1745, 235, 15);
            g.setColor(Color.BLUE);
            g.fillRect(1124, 1766, 400, 14);
            g.setColor(Color.WHITE);
            g.drawRect(2390, 1300, 125, 80);
            g.setColor(new Color(76, 151, 191));
            g.fillRect(2370, 1170, 85, 5);
            g.fillRect(2500, 1170, 85, 5);
            assertThat(vision.inspect(image)).isEqualTo(new ReplayVision.Observation(
                    ReplayVision.Health.MEDIUM, ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UPPER_LEFT, new HealthFill(235, 235, 470)));
            g.setColor(Color.GREEN);
            g.fillRect(1124, 1745, 353, 15);
            g.setColor(Color.BLACK);
            g.fillRect(2340, 1260, 540, 540);
            g.scale(2.5, 2.5);
            drawWave(g, true);
            assertThat(vision.inspect(image)).isEqualTo(new ReplayVision.Observation(
                    ReplayVision.Health.UNKNOWN, ReplayVision.Wave.BOTH, ReplayVision.Camera.UNKNOWN, new HealthFill(353, 353, 470)));
        } finally {
            g.dispose();
        }
    }

    @Test
    void usesTheVisibleFillForHealthAndAbstainsAtTheBandBoundary() {
        assertThat(vision.inspect(frame(g -> playerPanel(g, 58))).health()).isEqualTo(ReplayVision.Health.HIGH);
        assertThat(vision.inspect(frame(g -> playerPanel(g, 40))).health()).isEqualTo(ReplayVision.Health.MEDIUM);
        assertThat(vision.inspect(frame(g -> playerPanel(g, 15))).health()).isEqualTo(ReplayVision.Health.LOW);
        assertThat(vision.inspect(frame(g -> playerPanel(g, 48))).health()).isEqualTo(ReplayVision.Health.UNKNOWN);
        assertThat(vision.inspect(frame(g -> playerPanel(g, 0))).health()).isEqualTo(ReplayVision.Health.UNKNOWN);
    }

    @Test
    void readsTheGreenEdgeDuringDamageAnimationButRejectsObstruction() {
        var first = vision.inspect(frame(g -> playerPanel(g, 48)));
        var hit = vision.inspect(frame(g -> {
            playerPanel(g, 36);
            g.setColor(Color.GRAY);
            g.fillRect(88, 569, 12, 11);
            g.setColor(Color.RED);
            g.fillRect(90, 569, 8, 11);
        }));
        assertThat(first.health()).isEqualTo(ReplayVision.Health.UNKNOWN);
        assertThat(first.fill().fellTo(hit.fill())).isTrue();
        assertThat(hit.fill()).isEqualTo(new HealthFill(36, 36, 64));
        assertThat(vision.inspect(frame(g -> {
            playerPanel(g, 48);
            g.setColor(Color.WHITE);
            g.fillRect(75, 569, 12, 11);
        })).fill()).isNull();
    }

    @Test
    void requiresMultipleSmallBarsAndLeavesTheOtherTeamUnknown() {
        assertThat(vision.inspect(frame(g -> drawWave(g, false))).wave()).isEqualTo(ReplayVision.Wave.BLUE_VISIBLE);
        assertThat(vision.inspect(frame(g -> drawWave(g, true))).wave()).isEqualTo(ReplayVision.Wave.BOTH);
        var heroOnly = vision.inspect(frame(g -> {
            g.setColor(new Color(210, 65, 63));
            g.fillRect(460, 235, 69, 3);
            g.fillRect(550, 258, 67, 3);
        }));
        assertThat(heroOnly.wave()).isEqualTo(ReplayVision.Wave.UNKNOWN);
        var separated = vision.inspect(frame(g -> {
            g.setColor(new Color(76, 151, 191));
            g.fillRect(575, 188, 34, 2);
            g.fillRect(485, 494, 34, 2);
        }));
        assertThat(separated.wave()).isEqualTo(ReplayVision.Wave.UNKNOWN);
    }

    @Test
    void readsAViewportQuadrantAndAbstainsOnConflictingEdges() {
        var clear = vision.inspect(frame(g -> {
            g.setColor(Color.WHITE);
            g.drawRect(985, 550, 41, 26);
        }));
        assertThat(clear.camera()).isEqualTo(ReplayVision.Camera.UPPER_LEFT);
        var ambiguous = vision.inspect(frame(g -> {
            g.setColor(Color.WHITE);
            g.drawRect(985, 550, 41, 26);
            g.drawRect(1090, 665, 41, 26);
        }));
        assertThat(ambiguous.camera()).isEqualTo(ReplayVision.Camera.UNKNOWN);
        assertThat(vision.inspect(frame(g -> {
            g.setColor(Color.WHITE);
            g.drawLine(990, 551, 1030, 551);
        })).camera()).isEqualTo(ReplayVision.Camera.UNKNOWN);
    }

    @Test
    void reportsUnknownForAnEmptyFrameOrAnUnvalidatedLayout() {
        var unknown = new ReplayVision.Observation(ReplayVision.Health.UNKNOWN,
                ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN);
        assertThat(vision.inspect(frame(g -> {}))).isEqualTo(unknown);
        assertThat(vision.inspect(new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB))).isEqualTo(unknown);
    }

    private BufferedImage frame(Consumer<Graphics2D> paint) {
        var image = new BufferedImage(1152, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            paint.accept(graphics);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private void playerPanel(Graphics2D graphics, int length) {
        graphics.setColor(new Color(14, 178, 58));
        graphics.fillRect(52, 569, length, 11);
        graphics.setColor(new Color(32, 125, 195));
        graphics.fillRect(52, 583, 62, 11);
    }

    private void drawWave(Graphics2D graphics, boolean both) {
        graphics.setColor(new Color(76, 151, 191));
        graphics.fillRect(560, 239, 34, 2);
        graphics.fillRect(590, 272, 36, 2);
        if (both) {
            graphics.setColor(new Color(210, 65, 63));
            graphics.fillRect(653, 221, 34, 2);
            graphics.fillRect(678, 257, 36, 2);
        }
    }
}
