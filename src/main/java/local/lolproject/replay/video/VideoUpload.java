package local.lolproject.replay.video;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

public interface VideoUpload {
    record Imported(UUID id, boolean duplicate) {}

    @FunctionalInterface
    interface Content {
        InputStream open() throws IOException;
    }

    Imported store(Content content, String filename) throws IOException;
}
