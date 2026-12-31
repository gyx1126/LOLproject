package local.lolproject.replay.video;

import java.awt.image.BufferedImage;

@FunctionalInterface
public interface FrameAnalyzer<T> {
    T inspect(BufferedImage frame);
}
