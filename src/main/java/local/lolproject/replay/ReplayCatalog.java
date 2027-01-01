package local.lolproject.replay;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import static local.lolproject.replay.MysqlQueue.bind;
import static local.lolproject.replay.MysqlQueue.update;

@Repository
class ReplayCatalog {
    record Video(UUID id, String name, long bytes, long importedAt, long durationMs, int width, int height,
                 String digest) {}
    record Entry(UUID id, String name, long bytes, long importedAt, long durationMs, int width, int height,
                 boolean available, int queued, int running, int succeeded, int failed) {}
    record Page(long total, List<Entry> items) {}
    record Jobs(long total, List<FrameJob> items) {}

    private final CatalogDatabase db;
    private final ReplayFiles files;

    ReplayCatalog(CatalogDatabase db, ReplayFiles files) {
        this.db = db;
        this.files = files;
    }

    static void create(Connection c, boolean mysql) throws SQLException {
        try (var s = c.createStatement()) {
            String indexes = mysql ? ", INDEX video_time(imported_at,id), INDEX video_hash(digest)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : ")";
            s.execute("""
                    CREATE TABLE IF NOT EXISTS replay_videos (
                      id CHAR(36) PRIMARY KEY, filename TEXT NOT NULL, byte_size BIGINT NOT NULL,
                      imported_at BIGINT NOT NULL, duration_ms BIGINT NOT NULL,
                      width INT NOT NULL, height INT NOT NULL, digest CHAR(64) NOT NULL
                    """ + indexes);
            if (!mysql) {
                s.execute("CREATE INDEX IF NOT EXISTS video_time ON replay_videos(imported_at,id)");
                s.execute("CREATE INDEX IF NOT EXISTS video_hash ON replay_videos(digest)");
            }
        }
    }

    private static Video read(ResultSet r) throws SQLException {
        return new Video(UUID.fromString(r.getString("id")), r.getString("filename"), r.getLong("byte_size"),
                r.getLong("imported_at"), r.getLong("duration_ms"), r.getInt("width"), r.getInt("height"),
                r.getString("digest"));
    }

    private static void insert(Connection c, Video v) throws SQLException {
        update(c, "INSERT INTO replay_videos(id,filename,byte_size,imported_at,duration_ms,width,height,digest)"
                + " VALUES(?,?,?,?,?,?,?,?)", v.id, v.name, v.bytes, v.importedAt, v.durationMs, v.width, v.height, v.digest);
    }

    private static Video find(Connection c, UUID id) throws SQLException {
        try (var s = bind(c, "SELECT * FROM replay_videos WHERE id=?", id); var r = s.executeQuery()) {
            return r.next() ? read(r) : null;
        }
    }

    static void copy(Connection source, Connection target) throws SQLException {
        try (var s = source.createStatement(); var r = s.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='replay_videos'")) {
            if (!r.next()) return; // A pre-catalog SQLite database.
        }
        try (var s = source.createStatement(); var r = s.executeQuery("SELECT * FROM replay_videos")) {
            while (r.next()) {
                Video v = read(r);
                Video existing = find(target, v.id);
                if (existing == null) insert(target, v);
                else if (!existing.equals(v)) throw new SQLException("录像元数据冲突 " + v.id);
            }
        }
    }

    long durationMs(UUID id) {
        return db.catalog(false, c -> {
            Video video = find(c, id);
            return video == null ? 0L : video.durationMs();
        });
    }

    boolean playerHud(UUID id) {
        return db.catalog(false, c -> {
            Video video = find(c, id);
            return video != null && video.width == 2880 && video.height == 1800;
        });
    }

    boolean known(UUID id) { return db.catalog(false, c -> find(c, id) != null); }

    void registerLegacy(Video video) {
        db.catalog(true, c -> {
            if (find(c, video.id) == null) insert(c, video);
            return null;
        });
    }

    UUID publish(Video video, java.util.function.Consumer<UUID> move) {
        return db.catalog(true, c -> {
            UUID missing = null;
            try (var s = bind(c, "SELECT id FROM replay_videos WHERE digest=? ORDER BY imported_at,id", video.digest);
                 var r = s.executeQuery()) {
                while (r.next()) {
                    UUID id = UUID.fromString(r.getString(1));
                    if (java.nio.file.Files.isRegularFile(files.path(id))) return id;
                    if (missing == null) missing = id;
                }
            }
            if (missing != null) {
                move.accept(missing);
                return missing;
            }
            move.accept(video.id);
            insert(c, video);
            return video.id;
        });
    }

    Page page(int page, int size) {
        return db.catalog(false, c -> {
            long total;
            try (var s = c.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM replay_videos")) {
                r.next();
                total = r.getLong(1);
            }
            var videos = new ArrayList<Video>();
            try (var s = bind(c, "SELECT * FROM replay_videos ORDER BY imported_at DESC,id DESC LIMIT ? OFFSET ?",
                    size, (long) (page - 1) * size); var r = s.executeQuery()) {
                while (r.next()) videos.add(read(r));
            }
            if (videos.isEmpty()) return new Page(total, List.of());
            var counts = new HashMap<UUID, EnumMap<FrameJob.State, Integer>>();
            String in = String.join(",", Collections.nCopies(videos.size(), "?"));
            try (var s = bind(c, "SELECT replay_id,state,COUNT(*) FROM frame_jobs WHERE replay_id IN (" + in
                    + ") GROUP BY replay_id,state", videos.stream().map(Video::id).toArray());
                 var r = s.executeQuery()) {
                while (r.next()) {
                    var values = counts.computeIfAbsent(UUID.fromString(r.getString(1)), k -> new EnumMap<>(FrameJob.State.class));
                    values.put(FrameJob.State.valueOf(r.getString(2)), r.getInt(3));
                }
            }
            return new Page(total, videos.stream().map(v -> {
                var n = counts.getOrDefault(v.id, new EnumMap<>(FrameJob.State.class));
                return new Entry(v.id, v.name, v.bytes, v.importedAt, v.durationMs, v.width, v.height,
                        java.nio.file.Files.isRegularFile(files.path(v.id)),
                        n.getOrDefault(FrameJob.State.QUEUED, 0), n.getOrDefault(FrameJob.State.RUNNING, 0),
                        n.getOrDefault(FrameJob.State.SUCCEEDED, 0), n.getOrDefault(FrameJob.State.FAILED, 0));
            }).toList());
        });
    }

    Jobs jobs(UUID id, int page, int size) {
        return db.catalog(false, c -> {
            long total;
            try (var s = bind(c, "SELECT COUNT(*) FROM frame_jobs WHERE replay_id=?", id); var r = s.executeQuery()) {
                r.next();
                total = r.getLong(1);
            }
            var items = new ArrayList<FrameJob>();
            try (var s = bind(c, "SELECT id,at_ms,state,error FROM frame_jobs WHERE replay_id=? ORDER BY at_ms LIMIT ? OFFSET ?",
                    id, size, (long) (page - 1) * size); var r = s.executeQuery()) {
                while (r.next()) items.add(new FrameJob(UUID.fromString(r.getString(1)), id, r.getLong(2),
                        FrameJob.State.valueOf(r.getString(3)), r.getString(4)));
            }
            return new Jobs(total, items);
        });
    }
}
