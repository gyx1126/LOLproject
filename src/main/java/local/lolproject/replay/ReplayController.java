package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import local.lolproject.replay.video.VideoUpload;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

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

    private final ReplayFiles replays;
    private final VideoFrames frames;
    private final VideoUpload library;
    private final ReplayCatalog catalog;

    ReplayController(ReplayFiles replays, VideoFrames frames, VideoUpload library, ReplayCatalog catalog) {
        this.replays = replays;
        this.frames = frames;
        this.library = library;
        this.catalog = catalog;
    }

    @GetMapping
    ResponseEntity<ReplayCatalog.Page> history(@RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "5") int size) {
        validate(page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(catalog.page(page, size));
    }

    @GetMapping("/{id}/frame-jobs")
    ResponseEntity<ReplayCatalog.Jobs> jobs(@PathVariable UUID id, @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "10") int size) {
        validate(page, size);
        replays.require(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(catalog.jobs(id, page, size));
    }

    private static void validate(int page, int size) {
        if (page < 1 || size < 1 || size > 50) throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "页码从 1 开始，每页可取 1 至 50 条。");
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> importReplay(@RequestParam("video") MultipartFile video) throws IOException {
        String filename = video.getOriginalFilename();
        if (video.isEmpty() || filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            return ResponseEntity.badRequest().body(
                    ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "请选择一个非空的 MP4 录像。"));
        }

        var saved = library.store(video::getInputStream, filename);
        URI videoUrl = URI.create("/api/replays/" + saved.id() + "/video");
        return ResponseEntity.status(saved.duplicate() ? HttpStatus.OK : HttpStatus.CREATED).location(videoUrl)
                .body(new ImportedReplay(saved.id(), videoUrl, saved.duplicate()));
    }

    @GetMapping("/{id}/video")
    ResponseEntity<Resource> video(@PathVariable UUID id) {
        Path path = replays.path(id);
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
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_PNG)
                .body(frames.preview(id, atMs));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail uploadTooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE, "录像大小超过 4 GB。");
    }

    record ImportedReplay(UUID id, URI videoUrl, boolean duplicate) {}
}
