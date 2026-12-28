package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

/** Detect byte-identical files. Different clips of the same match still require manual grouping. */
final class HoldoutVideos {
    private HoldoutVideos() {}

    static void check(List<String> history, List<String> incoming) throws IOException {
        if (history.isEmpty() || incoming.isEmpty()) throw new IllegalArgumentException("历史或待测录像清单为空");
        var known = new HashSet<String>();
        for (String path : history) known.add(fingerprint(path));
        var batch = new HashSet<String>();
        for (int index = 0; index < incoming.size(); index++) {
            String hash = fingerprint(incoming.get(index));
            String id = "P" + (index + 1);
            if (known.contains(hash)) throw new IllegalArgumentException(id + " 与历史录像重复");
            if (!batch.add(hash)) throw new IllegalArgumentException(id + " 与同批录像重复");
        }
    }

    private static String fingerprint(String path) throws IOException {
        if (path.isBlank() || !Files.isRegularFile(Path.of(path)) || Files.size(Path.of(path)) == 0) {
            throw new IOException("录像清单中存在空行、缺失或空文件");
        }
        try (var stream = Files.newInputStream(Path.of(path))) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[128 * 1024];
            for (int n; (n = stream.read(buffer)) != -1;) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
