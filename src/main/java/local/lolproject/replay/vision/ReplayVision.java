package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;

public final class ReplayVision {
    private final HealthBarDetector health = new HealthBarDetector();
    private final MinionWaveDetector wave = new MinionWaveDetector();
    private final MinimapDetector camera = new MinimapDetector();

    public Observation inspect(BufferedImage image) {
        if (PlayerHud.supports(image)) {
            var pixels = PlayerHud.normalize(image);
            return new Observation(health.detectPlayer(image), wave.detect(pixels), camera.detect(pixels));
        }
        if (image.getWidth() != ReplayPixels.WIDTH || image.getHeight() != ReplayPixels.HEIGHT) {
            return new Observation(Health.UNKNOWN, Wave.UNKNOWN, Camera.UNKNOWN);
        }
        var pixels = new ReplayPixels(image);
        return new Observation(health.detect(pixels), wave.detect(pixels), camera.detect(pixels));
    }

    public enum Health { HIGH, MEDIUM, LOW, UNKNOWN }

    public enum Wave { BOTH, RED_VISIBLE, BLUE_VISIBLE, UNKNOWN }

    public enum Camera { UNKNOWN, UPPER_LEFT, UPPER_RIGHT, LOWER_LEFT, LOWER_RIGHT }

    public record Observation(Health health, Wave wave, Camera camera) {}
}
