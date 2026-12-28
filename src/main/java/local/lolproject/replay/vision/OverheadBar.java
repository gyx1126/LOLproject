package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;
import static local.lolproject.replay.vision.ReplayPixels.*;

/** Window capture with an 80-pixel yellow player bar above a blue resource bar. */
public record OverheadBar(int x, int y, HealthFill fill) {
    public static boolean supports(BufferedImage image) {
        return image.getWidth() == 1280 && image.getHeight() == 720;
    }

    public static OverheadBar find(BufferedImage image) {
        if (!supports(image)) return null;
        int[] rgb = image.getRGB(0, 0, 1280, 720, null, 0, 1280);
        OverheadBar result = null;
        for (int y = 48; y < 620; y++) {
            int run = 0;
            for (int x = 100; x < 1279; x++) {
                int pixel = rgb[y * 1280 + x];
                if (blue(pixel) > 120 && blue(pixel) - red(pixel) > 60 && blue(pixel) - green(pixel) > 15) {
                    run++;
                    continue;
                }
                if (run >= 24 && run <= 82 && x - run < 1195) {
                    int start = x - run;
                    int length = measure(rgb, start, y);
                    if (length > 0) {
                        if (result != null && (Math.abs(result.x - start) > 4 || Math.abs(result.y - y) > 3)) {
                            return null;
                        }
                        result = new OverheadBar(start, y, new HealthFill(length, length, 80));
                    }
                }
                run = 0;
            }
        }
        return result;
    }

    private static int measure(int[] rgb, int x, int y) {
        int length = 0, yellow = 0, dark = 0;
        for (int dx = 0; dx < 80; dx++) {
            int base = (y - 3) * 1280 + x + dx;
            if (dark(rgb[base]) || dark(rgb[base + 1280])) dark++;
            int votes = 0;
            for (int dy = 1; dy <= 6; dy++) {
                int c = rgb[base - dy * 1280];
                if (red(c) > 155 && green(c) > 118 && red(c) - blue(c) > 65) votes++;
            }
            if (votes >= 3) {
                if (dx - length > 4) return 0;
                length = dx + 1;
                yellow++;
            }
        }
        return dark >= 67 && yellow >= 5 && yellow >= length * 0.68 ? length : 0;
    }

    private static boolean dark(int c) {
        return green(c) < 65 && blue(c) < 75;
    }
}
