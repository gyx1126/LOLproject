package local.lolproject.replay;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/replays")
class ReplayController {

    private final Path directory;
    private final FfmpegFrameExtractor frames;

    ReplayController(@Value("${replay.directory}") String directory, FfmpegFrameExtractor frames) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.frames = frames;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> importReplay(@RequestParam("video") MultipartFile video) throws IOException {
        String filename = video.getOriginalFilename();
        if (video.isEmpty() || filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            return ResponseEntity.badRequest().body(
                    ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "请选择一个非空的 MP4 录像。"));
        }

        UUID id = UUID.randomUUID();
        Files.createDirectories(directory);
        Path staged = Files.createTempFile(directory, "upload-", ".part");
        try {
            video.transferTo(staged.toFile());
            Files.move(staged, replayPath(id));
        } finally {
            Files.deleteIfExists(staged);
        }

        URI videoUrl = URI.create("/api/replays/" + id + "/video");
        return ResponseEntity.created(videoUrl).body(new ImportedReplay(id, videoUrl));
    }

    @GetMapping("/{id}/video")
    ResponseEntity<Resource> video(@PathVariable UUID id) {
        Path path = replayPath(id);
        if (!Files.isRegularFile(path)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("video/mp4"))
                .body(new FileSystemResource(path));
    }

    @GetMapping("/{id}/frame")
    ResponseEntity<byte[]> frame(@PathVariable UUID id, @RequestParam long atMs) throws IOException {
        if (atMs < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像时间不能小于零。");
        }
        Path path = replayPath(id);
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这段录像。");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_PNG)
                .body(frames.extract(path, atMs));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail uploadTooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE, "录像大小超过 4 GB。");
    }

    private Path replayPath(UUID id) {
        return directory.resolve(id + ".mp4");
    }

    record ImportedReplay(UUID id, URI videoUrl) {}
}
