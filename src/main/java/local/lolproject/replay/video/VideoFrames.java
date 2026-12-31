package local.lolproject.replay.video;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;

/** A local video addressed by ID and milliseconds. Sync and queued reads share one decoder. */
public final class VideoFrames {
    public interface Source {
        Path require(UUID id);
    }

    public interface Decoder {
        byte[] extract(Path video, long atMs) throws IOException;
        byte[] extractQueued(Path video, long atMs) throws IOException;
    }

    public interface Results {
        byte[] result(UUID jobId);
    }

    private final Source source;
    private final Decoder decoder;

    public VideoFrames(Source source, Decoder decoder) {
        this.source = source;
        this.decoder = decoder;
    }

    public void require(UUID videoId) { source.require(videoId); }

    public byte[] preview(UUID videoId, long atMs) throws IOException {
        return decoder.extract(source.require(videoId), checked(atMs));
    }

    public byte[] execute(UUID videoId, long atMs) throws IOException {
        return decoder.extractQueued(source.require(videoId), checked(atMs));
    }

    private static long checked(long ms) {
        if (ms < 0) throw new IllegalArgumentException("Negative video timestamp");
        return ms;
    }

    public BufferedImage image(UUID videoId, long atMs) throws IOException {
        return decode(preview(videoId, atMs));
    }

    public static BufferedImage decode(byte[] encoded) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(encoded));
        if (image == null) throw new IOException("Unreadable video frame");
        return image;
    }
}
