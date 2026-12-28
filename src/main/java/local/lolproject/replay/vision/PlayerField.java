package local.lolproject.replay.vision;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** Map the central battlefield to the same scale as the practice window, without stretching. */
public final class PlayerField {
    private PlayerField() {}

    public static PracticeScene inspect(BufferedImage source) {
        if (!PlayerHud.supports(source)) return null;
        var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            // Align the thin blue resource row to the two-pixel sampling grid.
            g.drawImage(source, 0, 0, 1280, 720, 160, 181, 2720, 1621, null);
        } finally {
            g.dispose();
        }
        return PracticeScene.inspect(image, OverheadBar.find(image));
    }
}
