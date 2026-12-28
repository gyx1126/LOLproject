package local.lolproject.replay.vision;

/** Plausible filled lengths in pixels. A dark or obscured HUD has no measurement. */
public record HealthFill(int min, int max, int width) {
    public HealthFill {
        if (width <= 0 || min < 0 || min > max || max > width) {
            throw new IllegalArgumentException("Invalid health bar bounds");
        }
    }

    public boolean fellTo(HealthFill after) {
        return after != null && width == after.width && min - after.max >= 3;
    }
}
