package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static local.lolproject.replay.vision.ReplayPixels.*;

/** Fixed spectator HUD only. All points are in native video pixels. */
public record TowerScene(Point target, Point tower, Point shot, boolean ambiguous) {
    public record Point(int x, int y) {
        public double distance(Point other) { return Math.hypot(x - other.x, y - other.y); }
    }

    private static final byte SHOT = 1, PILLAR = 2;
    private static final int[] NEIGHBORS = {1, -1, WIDTH, -WIDTH};
    private static final TowerScene UNSUPPORTED = new TowerScene(null, null, null, true);

    public static TowerScene inspect(BufferedImage image, HealthFill fill) {
        return inspect(image, fill, null);
    }

    public static TowerScene inspect(BufferedImage image, HealthFill fill, Point previous) {
        if (image.getWidth() != WIDTH || image.getHeight() != HEIGHT || fill == null || fill.width() != 64) {
            return UNSUPPORTED;
        }
        var pixels = new ReplayPixels(image);
        var mask = new byte[WIDTH * HEIGHT];
        var bars = new ArrayList<Point>();
        // Leave the scoreboard, team panels, minimap and HUD outside the search.
        for (int y = 45; y < 550; y++) {
            int run = 0;
            for (int x = 100; x < WIDTH - 82; x++) {
                int color = pixels.get(x, y);
                int r = red(color), g = green(color), b = blue(color);
                if (r > 210 && r - b > 35 && b - g > 36 && b > 86 && g < 155) {
                    mask[y * WIDTH + x] = SHOT;
                } else if (b > 78 && r > 48 && b - r > 15 && r - g > 19 && g < 74) {
                    mask[y * WIDTH + x] = PILLAR;
                }
                if (b > 134 && g > 85 && b - r > 58 && g - r > 18 && b - g > 24) {
                    run++;
                } else {
                    if (run > 20 && Math.abs(run - fill.min()) <= 5 && y > 100) {
                        // Require a second row. A hero stands below the middle of its 64px bar.
                        var center = new Point(x - run + 32, y + 75);
                        if (previous == null || previous.distance(center) <= 90) bars.add(center);
                    }
                    run = 0;
                }
            }
        }
        var target = uniqueBar(bars);
        var pillars = new ArrayList<Point>();
        var shots = new ArrayList<Point>();
        int[] queue = new int[mask.length];
        for (int i = 0; i < mask.length; i++) {
            byte kind = mask[i];
            if (kind == 0) continue;
            var blob = component(mask, queue, i, kind);
            if (kind == SHOT && blob.area >= 220 && blob.area <= 1300
                    && blob.width >= 14 && blob.width <= 85 && blob.height >= 12 && blob.height <= 85) {
                shots.add(blob.center);
            }
            if (kind == PILLAR && blob.area >= 400 && blob.height >= 42 && blob.height <= 90
                    && blob.width <= 55) pillars.add(blob.center);
        }
        return new TowerScene(target, pairedPillars(pillars), shots.size() == 1 ? shots.getFirst() : null,
                shots.size() > 1);
    }

    private static Point uniqueBar(List<Point> bars) {
        Point found = null;
        for (int i = 0; i < bars.size(); i++) {
            var current = bars.get(i);
            for (int j = i - 1; j >= 0 && current.y - bars.get(j).y <= 2; j--) {
                if (current.distance(bars.get(j)) > 5) continue;
                if (found != null && found.distance(current) > 12) return null;
                found = current;
            }
        }
        return found;
    }

    private static Point pairedPillars(List<Point> pillars) {
        Point tower = null;
        for (var left : pillars) {
            for (var right : pillars) {
                int gap = right.x - left.x;
                if (gap < 45 || gap > 100 || Math.abs(left.y - right.y) > 30) continue;
                if (tower != null) return null;
                // Estimate the launch point above the two violet supports.
                tower = new Point((left.x + right.x) / 2, (left.y + right.y) / 2 - 155);
            }
        }
        return tower;
    }

    private record Blob(Point center, int area, int width, int height) {}

    private static Blob component(byte[] mask, int[] queue, int start, byte kind) {
        int size = 1, left = WIDTH, right = 0, top = HEIGHT, bottom = 0;
        queue[0] = start;
        mask[start] = 0;
        for (int k = 0; k < size; k++) {
            int pos = queue[k], x = pos % WIDTH, y = pos / WIDTH;
            left = Math.min(left, x);
            right = Math.max(right, x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
            // Scan bounds keep a zero-valued border around every component.
            for (int offset : NEIGHBORS) {
                int next = pos + offset;
                if (mask[next] == kind) {
                    mask[next] = 0;
                    queue[size++] = next;
                }
            }
        }
        return new Blob(new Point((left + right) / 2, (top + bottom) / 2), size, right - left + 1, bottom - top + 1);
    }
}
