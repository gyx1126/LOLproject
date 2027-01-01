package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;

import static local.lolproject.replay.vision.ReplayPixels.blue;
import static local.lolproject.replay.vision.ReplayPixels.green;
import static local.lolproject.replay.vision.ReplayPixels.red;

final class HealthBarDetector {
    private static final int LEFT = 52;
    private static final int RIGHT = 115;
    private static final int WIDTH = RIGHT - LEFT + 1;

    HealthFill detect(ReplayPixels image) {
        int separator = 0;
        int mana = 0;
        for (int x = LEFT; x <= RIGHT; x++) {
            if (isDark(image.get(x, 581))) separator++;
            int pixel = image.get(x, 593);
            if (blue(pixel) > 110 && blue(pixel) - red(pixel) > 45 && blue(pixel) - green(pixel) > 18) mana++;
        }
        if (separator < 55 || mana < 12 || !isDark(image.get(48, 570))) {
            return null;
        }

        int shortest = WIDTH;
        int longest = 0;
        // Use the rows below the white health numbers, which interrupt the top of the fill.
        for (int y = 578; y <= 579; y++) {
            int filled = LEFT;
            for (; filled <= RIGHT && isHealthGreen(image.get(filled, y)); filled++) {}
            int length = filled - LEFT;
            if (length < 4 || !validTail(image, filled, y)) return null;
            shortest = Math.min(shortest, length);
            longest = Math.max(longest, length);
        }
        if (longest - shortest > 4) return null;
        return new HealthFill(shortest, longest, WIDTH);
    }

    HealthFill detectPlayer(BufferedImage image) {
        return detectStrip(image.getSubimage(1124, 1744, 470, 28));
    }

    HealthFill detectStrip(BufferedImage image) {
        int lastGreen = 0;
        int firstEmpty = 470;
        int filled = 0;
        int empty = 0;
        int separator = 0;
        int mana = 0;
        // Vote by column so white digits and regeneration text can obscure part of the bar.
        for (int x = 0; x < 470; x++) {
            if (isDark(image.getRGB(x, 18))) separator++;
            int resource = image.getRGB(x, 26);
            if (blue(resource) > 110 && blue(resource) - green(resource) > 25) mana++;
            int greens = 0;
            int dark = 0;
            for (int y = 1; y <= 15; y++) {
                int pixel = image.getRGB(x, y);
                if (green(pixel) > 80 && green(pixel) - Math.max(red(pixel), blue(pixel)) > 45) greens++;
                if (isDark(pixel) || isDamageTrail(pixel)) dark++;
            }
            if (greens >= 7) {
                if (empty > 8) return null;
                filled++;
                lastGreen = x + 1;
                firstEmpty = 470;
            } else if (dark >= 7) {
                if (firstEmpty == 470) firstEmpty = x;
                empty++;
            }
        }
        if (separator < 440 || mana < 30 || filled < 12 || filled + empty < 375) {
            return null;
        }
        // Treat obscured columns as uncertain and require both bounds to agree.
        return new HealthFill(lastGreen, firstEmpty, 470);
    }

    ReplayVision.Health band(HealthFill fill) {
        if (fill == null) return ReplayVision.Health.UNKNOWN;
        var lower = band((double) fill.min() / fill.width());
        return lower == band((double) fill.max() / fill.width()) ? lower : ReplayVision.Health.UNKNOWN;
    }

    private ReplayVision.Health band(double fraction) {
        if (Math.abs(fraction - 0.75) <= 0.035 || Math.abs(fraction - 1.0 / 3) <= 0.035) {
            return ReplayVision.Health.UNKNOWN;
        }
        if (fraction > 0.75) return ReplayVision.Health.HIGH;
        return fraction < 1.0 / 3 ? ReplayVision.Health.LOW : ReplayVision.Health.MEDIUM;
    }

    private boolean isHealthGreen(int pixel) {
        return green(pixel) > 104 && green(pixel) - red(pixel) > 45 && green(pixel) - blue(pixel) > 54;
    }

    private boolean validTail(ReplayPixels image, int start, int y) {
        // Compression can blend two pixels on each side of the red animation.
        int first = start;
        while (first <= RIGHT && first < start + 3 && !isDamageTrail(image.get(first, y))) first++;
        int end = first;
        while (end <= RIGHT && isDamageTrail(image.get(end, y))) end++;
        boolean trail = first - start <= 2 && end - first >= 2;
        int noise = 0;
        for (int x = trail ? end : start; x <= RIGHT; x++) {
            int pixel = image.get(x, y);
            if (isDark(pixel)) continue;
            if (trail && (x >= end + 2 || isHealthGreen(pixel))) return false;
            if (++noise > 3) return false;
        }
        return true;
    }

    private boolean isDamageTrail(int pixel) {
        return red(pixel) > 105 && red(pixel) - Math.max(green(pixel), blue(pixel)) > 48;
    }

    private boolean isDark(int pixel) {
        return Math.max(red(pixel), Math.max(green(pixel), blue(pixel))) < 72;
    }
}
