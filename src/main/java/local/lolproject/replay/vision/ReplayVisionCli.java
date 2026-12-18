package local.lolproject.replay.vision;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;

public final class ReplayVisionCli {
    private ReplayVisionCli() {}

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            throw new IllegalArgumentException("Supply one or more local frame images.");
        }
        var vision = new ReplayVision();
        System.out.println("file,health,wave,camera");
        for (String argument : args) {
            Path path = Path.of(argument);
            var image = ImageIO.read(path.toFile());
            if (image == null) {
                throw new IOException("Cannot decode " + path.getFileName());
            }
            var result = vision.inspect(image);
            System.out.printf("%s,%s,%s,%s%n", path.getFileName(),
                    label(result.health()), label(result.wave()), label(result.camera()));
        }
    }

    private static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
