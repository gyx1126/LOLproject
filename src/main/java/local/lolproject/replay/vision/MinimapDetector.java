package local.lolproject.replay.vision;

import static local.lolproject.replay.vision.ReplayPixels.blue;
import static local.lolproject.replay.vision.ReplayPixels.green;
import static local.lolproject.replay.vision.ReplayPixels.red;

final class MinimapDetector {
    private static final int LEFT = 973;
    private static final int TOP = 541;
    private static final int WIDTH = 173;
    private static final int HEIGHT = 172;

    ReplayVision.Camera detect(ReplayPixels image) {
        var horizontal = new int[HEIGHT][WIDTH + 1];
        var vertical = new int[WIDTH][HEIGHT + 1];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int value = isPale(image.get(LEFT + x, TOP + y)) ? 1 : 0;
                horizontal[y][x + 1] = horizontal[y][x] + value;
                vertical[x][y + 1] = vertical[x][y] + value;
            }
        }

        var scores = new int[ReplayVision.Camera.values().length];
        for (int y = 0; y < HEIGHT - 23; y++) {
            for (int x = 0; x < WIDTH - 38; x++) {
                for (int height = 23; height <= 29 && y + height < HEIGHT; height++) {
                    int left = count(vertical[x], y, y + height);
                    for (int width = 38; width <= 45 && x + width < WIDTH; width++) {
                        int right = count(vertical[x + width], y, y + height);
                        if (Math.max(left, right) < 16) continue;
                        int top = count(horizontal[y], x, x + width);
                        int bottom = count(horizontal[y + height], x, x + width);
                        if (Math.max(top, bottom) < 24 || left + right + top + bottom < 56) continue;
                        int score = 2 * (Math.max(left, right) + Math.max(top, bottom))
                                + Math.min(left, right) + Math.min(top, bottom);
                        int quadrant = quadrant(x + width / 2, y + height / 2).ordinal();
                        scores[quadrant] = Math.max(scores[quadrant], score);
                    }
                }
            }
        }

        int best = 0;
        int next = 0;
        for (int index = 1; index < scores.length; index++) {
            if (scores[index] > scores[best]) {
                next = scores[best];
                best = index;
            } else {
                next = Math.max(next, scores[index]);
            }
        }
        return scores[best] - next < 10 ? ReplayVision.Camera.UNKNOWN : ReplayVision.Camera.values()[best];
    }

    private int count(int[] prefix, int from, int to) {
        return prefix[to + 1] - prefix[from];
    }

    private ReplayVision.Camera quadrant(int x, int y) {
        if (Math.abs(x - WIDTH / 2) < 6 || Math.abs(y - HEIGHT / 2) < 6) return ReplayVision.Camera.UNKNOWN;
        if (y < HEIGHT / 2) return x < WIDTH / 2 ? ReplayVision.Camera.UPPER_LEFT : ReplayVision.Camera.UPPER_RIGHT;
        return x < WIDTH / 2 ? ReplayVision.Camera.LOWER_LEFT : ReplayVision.Camera.LOWER_RIGHT;
    }

    private boolean isPale(int pixel) {
        int low = Math.min(red(pixel), Math.min(green(pixel), blue(pixel)));
        int high = Math.max(red(pixel), Math.max(green(pixel), blue(pixel)));
        return low > 125 && high - low < 44;
    }
}
