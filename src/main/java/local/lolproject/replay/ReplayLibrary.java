package local.lolproject.replay;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
class ReplayLibrary {
    record Imported(UUID id, boolean duplicate) {}
    private final ReplayFiles files;
    private final ReplayCatalog catalog;
    private final VideoMetadata metadata;

    ReplayLibrary(ReplayFiles files, ReplayCatalog catalog, VideoMetadata metadata) {
        this.files = files;
        this.catalog = catalog;
        this.metadata = metadata;
    }

    @PostConstruct
    void backfill() throws IOException {
        Files.createDirectories(files.directory());
        try (var paths = Files.newDirectoryStream(files.directory(), "*.mp4")) {
            for (var path : paths) {
                if (!Files.isRegularFile(path) || Files.isSymbolicLink(path)) continue;
                String name = path.getFileName().toString();
                UUID id;
                try { id = UUID.fromString(name.substring(0, name.length() - 4)); }
                catch (IllegalArgumentException ignored) { continue; }
                if (!files.path(id).equals(path) || catalog.known(id)) continue;
                try {
                    var hash = sha256();
                    try (var in = new DigestInputStream(Files.newInputStream(path), hash)) {
                        in.transferTo(OutputStream.nullOutputStream());
                    }
                    catalog.registerLegacy(describe(id, "历史录像 " + name.substring(0, 8), path,
                            Files.getLastModifiedTime(path).toMillis(), hash));
                } catch (IOException e) {
                    LoggerFactory.getLogger(ReplayLibrary.class).warn("Cannot index legacy video {}", id, e);
                }
            }
        }
    }

    Imported store(MultipartFile upload, String name) throws IOException {
        var id = UUID.randomUUID();
        var staged = Files.createTempFile(files.directory(), "upload-", ".part");
        try {
            var hash = sha256();
            try (var in = new DigestInputStream(upload.getInputStream(), hash);
                 var out = Files.newOutputStream(staged)) {
                in.transferTo(out);
            }
            String filename = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
            var video = describe(id, filename, staged, System.currentTimeMillis(), hash);
            var saved = catalog.publish(video, target -> {
                try { Files.move(staged, files.path(target)); }
                catch (IOException e) { throw new UncheckedIOException(e); }
            });
            return new Imported(saved, !saved.equals(id));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private ReplayCatalog.Video describe(UUID id, String name, Path file, long time, MessageDigest hash)
            throws IOException {
        var info = metadata.inspect(file);
        return new ReplayCatalog.Video(id, name, Files.size(file), time, info.durationMs(), info.width(),
                info.height(), HexFormat.of().formatHex(hash.digest()));
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
