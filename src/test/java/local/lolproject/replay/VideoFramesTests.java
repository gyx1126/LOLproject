package local.lolproject.replay;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import local.lolproject.replay.video.FrameAnalyzer;
import local.lolproject.replay.video.VideoFrames;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoFramesTests {
    @Test void supportsAlternativeDecoderAndNonGameAnalysis() throws Exception {
        var id = UUID.randomUUID();
        var path = Path.of("sample.mp4");
        var decoder = mock(VideoFrames.Decoder.class);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), "png", png);
        when(decoder.extract(path, 456)).thenReturn(png.toByteArray());
        when(decoder.extractQueued(path, 456)).thenReturn(new byte[]{7});
        var frames = new VideoFrames(key -> { assertEquals(id, key); return path; }, decoder);
        FrameAnalyzer<Integer> area = image -> image.getWidth() * image.getHeight();
        assertEquals(12, area.inspect(frames.image(id, 456)));
        assertArrayEquals(new byte[]{7}, frames.execute(id, 456));
        verify(decoder).extract(path, 456);
        verify(decoder).extractQueued(path, 456);
        verifyNoMoreInteractions(decoder);
    }

    @Test void rejectsNegativeTimeAndUndecodableResults() {
        var decoder = mock(VideoFrames.Decoder.class);
        var frames = new VideoFrames(id -> Path.of("sample.mp4"), decoder);
        assertThrows(IllegalArgumentException.class, () -> frames.preview(UUID.randomUUID(), -1));
        assertThrows(IllegalArgumentException.class, () -> frames.execute(UUID.randomUUID(), -1));
        verifyNoInteractions(decoder);
        assertThrows(IOException.class, () -> VideoFrames.decode(new byte[]{1}));
    }
}
