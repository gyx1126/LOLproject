package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;
import local.lolproject.replay.vision.PracticeScene.Spot;
import static local.lolproject.replay.vision.ReplayPixels.*;

/** Tower-specific cues on the normalized player view, relative to the player. */
public record TowerLock(Spot origin, boolean crowded) {
    public static TowerLock inspect(BufferedImage image, PracticeScene scene) {
        if (scene == null) return new TowerLock(null, true);
        Spot origin = null;
        // Two separated pillar edges locate the muzzle more reliably than one purple patch.
        for (var left : scene.towers()) {
            for (var right : scene.towers()) {
                int span = right.x() - left.x();
                if (span < 65 || span > 125 || Math.abs(left.y() - right.y()) > 30) continue;
                if (origin != null) return new TowerLock(null, true);
                origin = new Spot((left.x() + right.x()) / 2, (left.y() + right.y()) / 2);
            }
        }
        boolean crowded = scene.minions().size() >= 2 || (scene.enemy() && nearbyBar(image, scene.bar()));
        return new TowerLock(origin, crowded);
    }

    // A targeting ray also triggers the one-row enemy hint. Look for a horizontal dark upper edge.
    private static boolean nearbyBar(BufferedImage image, OverheadBar bar) {
        int cx = bar.x() + 40, cy = bar.y() + 90;
        int right = Math.min(image.getWidth(), cx + 440);
        int bottom = Math.min(image.getHeight() - 2, cy + 330);
        for (int y = Math.max(40, cy - 330); y < bottom; y++) {
            int run = 0, border = 0;
            for (int x = Math.max(100, cx - 440); x < right; x++) {
                if (redStrip(image.getRGB(x, y)) && redStrip(image.getRGB(x, y + 1))
                        && redStrip(image.getRGB(x, y + 2))) {
                    int edge = image.getRGB(x, y - 2);
                    if (Math.max(red(edge), Math.max(green(edge), blue(edge))) < 90) border++;
                    if (++run >= 40 && border * 4 >= run * 3) return true;
                } else {
                    run = 0;
                    border = 0;
                }
            }
        }
        return false;
    }

    private static boolean redStrip(int pixel) {
        int r = red(pixel);
        return r > 115 && r - green(pixel) > 40 && r - blue(pixel) > 30 && green(pixel) < 115;
    }
}
