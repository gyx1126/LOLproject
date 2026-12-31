package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class ReplayFiles implements VideoFrames.Source {
    private final Path directory;

    ReplayFiles(@Value("${replay.directory}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    Path path(UUID id) {
        return directory.resolve(id + ".mp4");
    }

    Path directory() { return directory; }

    public Path require(UUID id) {
        Path path = path(id);
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这段录像。");
        }
        return path;
    }
}
