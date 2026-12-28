package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static local.lolproject.replay.vision.ReplayPixels.*;

/** Coordinates below are relative to the player, compensating for camera motion. */
public record PracticeScene(OverheadBar bar, List<Spot> towers, List<Spot> bolts,
                            List<Spot> minions, List<Spot> darts, boolean enemy) {
    public record Spot(int x, int y) {
        public double radius() { return Math.hypot(x, y); }
        public double distance(Spot other) { return Math.hypot(x - other.x, y - other.y); }
        public boolean aligned(Spot other, double tolerance) {
            return x * other.x + y * other.y > 0
                    && Math.abs(x * other.y - y * other.x) <= radius() * tolerance;
        }
    }

    private static final int W = 1280, H = 720;
    private static final int[] STEPS = {1, -1, W, -W};

    public static PracticeScene inspect(BufferedImage image, OverheadBar bar) {
        if (bar == null) return null;
        int cx = bar.x() + 40, cy = bar.y() + 90;
        int[] rgb = image.getRGB(0, 0, W, H, null, 0, W);
        var mask = new byte[rgb.length];
        var towers = new ArrayList<Spot>();
        var bolts = new ArrayList<Spot>();
        var minions = new ArrayList<Spot>();
        var darts = new ArrayList<Spot>();
        boolean enemy = false;
        for (int y = 40; y < H - 1; y++) {
            int run = 0;
            for (int x = 100; x < W - 1; x++) {
                int k = y * W + x, c = rgb[k];
                int r = red(c), g = green(c), b = blue(c);
                if (r > 215 && b - g > 34 && b > 111 && r - b > 19 && g < 162) mask[k] = 1;
                else if (b > 78 && r > 48 && b - r > 15 && r - g > 19 && g < 74) mask[k] = 2;
                else if (r > 186 && g > 60 && r - g > 58 && b > 72 && b - g < 50 && b - g > -22) mask[k] = 3;
                if (r > 115 && r - g > 40 && r - b > 30 && g < 115) {
                    run++;
                    continue;
                }
                var offset = x - run / 2 - cx;
                if (run >= 50 && Math.abs(offset) < 440 && Math.abs(y - cy) < 330) enemy = true;
                if (run >= 20 && run <= 48 && Math.abs(offset) < 400 && Math.abs(y - cy) < 360) {
                    int mid = k - run / 2;
                    // Minion strips have a dark upper border and a second red row.
                    if (green(rgb[mid - W]) < 43 && red(rgb[mid + W]) - green(rgb[mid + W]) > 35
                            && green(rgb[mid]) > 54) minions.add(new Spot(offset, y - cy + 54));
                }
                run = 0;
            }
        }
        int[] queue = new int[rgb.length];
        for (int start = 0; start < mask.length; start++) {
            byte kind = mask[start];
            if (kind == 0) continue;
            int n = 1, left = W, right = 0, top = H, bottom = 0;
            mask[start] = 0;
            queue[0] = start;
            for (int i = 0; i < n; i++) {
                int p = queue[i], x = p % W, y = p / W;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
                for (int step : STEPS) {
                    if (mask[p + step] == kind) {
                        queue[n++] = p + step;
                        mask[p + step] = 0;
                    }
                }
            }
            int width = right - left + 1, height = bottom - top + 1;
            var center = new Spot((left + right) / 2 - cx, (top + bottom) / 2 - cy);
            if (kind == 1 && n >= 300 && n <= 3400 && width >= 24 && width <= 145 && height <= 120) {
                bolts.add(center);
            }
            if (kind == 2 && n >= 800 && height >= 65 && height <= 120 && width >= 20 && width <= 65) {
                towers.add(new Spot(center.x, center.y - 220));
            }
            if (kind == 3 && n >= 12 && n <= 175 && Math.max(width, height) >= 10
                    && Math.max(width, height) <= 40 && Math.min(width, height) <= 14) darts.add(center);
        }
        return new PracticeScene(bar, towers, bolts, minions, darts, enemy);
    }
}
