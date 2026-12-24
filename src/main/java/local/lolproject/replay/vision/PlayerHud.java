package local.lolproject.replay.vision;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

final class PlayerHud {
    static boolean supports(BufferedImage image) {
        return image.getWidth() == 2880 && image.getHeight() == 1800;
    }

    static ReplayPixels normalize(BufferedImage image) {
        var view = new BufferedImage(ReplayPixels.WIDTH, ReplayPixels.HEIGHT, BufferedImage.TYPE_INT_RGB);
        var graphics = view.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, view.getWidth(), view.getHeight(), null);
            // Keep teammate bars and the larger player minimap out of the minion scan.
            graphics.clearRect(925, 365, 227, 355);
            // Preserve thin white viewport edges that interpolation can erase.
            int[] row = new int[540];
            for (int y = 0; y < 540; y++) {
                image.getRGB(2340, 1260 + y, 540, 1, row, 0, 540);
                for (int x = 0; x < row.length; x++) {
                    if (MinimapDetector.isPale(row[x])) {
                        view.setRGB(973 + x * 173 / 540, 541 + y * 172 / 540, 0xffffff);
                    }
                }
            }
        } finally {
            graphics.dispose();
        }
        return new ReplayPixels(view);
    }
}
