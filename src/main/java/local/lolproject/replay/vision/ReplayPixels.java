package local.lolproject.replay.vision;

import java.awt.image.BufferedImage;

final class ReplayPixels {
    static final int WIDTH = 1152;
    static final int HEIGHT = 720;
    private final int[] data;

    ReplayPixels(BufferedImage image) {
        data = image.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);
    }

    int get(int x, int y) {
        return data[y * WIDTH + x];
    }

    static int red(int rgb) {
        return (rgb >>> 16) & 255;
    }

    static int green(int rgb) {
        return (rgb >>> 8) & 255;
    }

    static int blue(int rgb) {
        return rgb & 255;
    }
}
