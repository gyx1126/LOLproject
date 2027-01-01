package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;

public final class ReplayVision {
    private final HealthBarDetector health = new HealthBarDetector();
    private final MinionWaveDetector wave = new MinionWaveDetector();
    private final MinimapDetector camera = new MinimapDetector();

    public Observation inspect(BufferedImage image) {
        if (OverheadBar.supports(image)) {
            return croppedObservation(OverheadBar.find(image));
        }
        if (PlayerHud.supports(image)) {
            var pixels = PlayerHud.normalize(image);
            return observe(pixels, health.detectPlayer(image));
        }
        if (image.getWidth() != ReplayPixels.WIDTH || image.getHeight() != ReplayPixels.HEIGHT) {
            return new Observation(Health.UNKNOWN, Wave.UNKNOWN, Camera.UNKNOWN);
        }
        var pixels = new ReplayPixels(image);
        return observe(pixels, health.detect(pixels));
    }

    public Observation playerStrip(BufferedImage image) {
        var fill = image.getWidth() == 470 && image.getHeight() == 28 ? health.detectStrip(image) : null;
        if (fill != null && fill.max() - fill.min() > 12) fill = null;
        return new Observation(health.band(fill), Wave.UNKNOWN, Camera.UNKNOWN, fill);
    }

    public Observation croppedObservation(OverheadBar bar) {
        var fill = bar == null ? null : bar.fill();
        return new Observation(health.band(fill), Wave.UNKNOWN, Camera.UNKNOWN, fill);
    }

    private Observation observe(ReplayPixels pixels, HealthFill fill) {
        var band = health.band(fill);
        // Large gaps can be overlays rather than an edge of the health bar.
        if (fill != null && fill.max() - fill.min() > 12) fill = null;
        return new Observation(band, wave.detect(pixels), camera.detect(pixels), fill);
    }

    public enum Health { HIGH, MEDIUM, LOW, UNKNOWN }

    public enum Wave { BOTH, RED_VISIBLE, BLUE_VISIBLE, UNKNOWN }

    public enum Camera { UNKNOWN, UPPER_LEFT, UPPER_RIGHT, LOWER_LEFT, LOWER_RIGHT }

    public record Observation(Health health, Wave wave, Camera camera, HealthFill fill) {
        public Observation(Health health, Wave wave, Camera camera) {
            this(health, wave, camera, null);
        }
    }
}
