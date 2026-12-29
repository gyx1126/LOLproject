package local.lolproject.replay;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;
import javax.sql.DataSource;

import static local.lolproject.replay.MysqlQueue.*;

/** Offline copy only. Never run SQLite startup recovery against the source. */
final class FrameJobMigration {
    private FrameJobMigration() {}

    static void run(Path file) throws Exception {
        try (var pool = MysqlQueue.pool()) {
            int count = copy(file, pool);
            System.out.println("已核对 " + count + " 条抽帧任务，SQLite 源文件保留。");
        }
    }

    static int copy(Path file, DataSource pool) throws Exception {
        Path source = file.toRealPath();
        if (!Files.isRegularFile(source)) throw new IllegalArgumentException("需要 SQLite 文件");
        var lock = SqliteFrameJobStore.lock(source.resolveSibling(source.getFileName() + ".lock"));
        try (FileChannel channel = lock.channel();
             var sqlite = DriverManager.getConnection("jdbc:sqlite:" + source.toUri().toASCIIString() + "?mode=ro");
             var query = sqlite.createStatement();
             var rows = query.executeQuery("SELECT id,replay_id,at_ms,state,queued_at,error,png FROM frame_jobs")) {
            initialize(pool);
            return transaction(pool, target -> {
                lockSubmissions(target);
                long existing;
                try (var s = target.createStatement(); var count = s.executeQuery("SELECT COUNT(*) FROM frame_jobs")) {
                    count.next();
                    existing = count.getLong(1);
                }
                int total = 0;
                while (rows.next()) {
                    verifyRow(rows, target, existing == 0);
                    total++;
                }
                if (existing != 0 && existing != total) throw new IllegalStateException("目标库有其他任务，取消迁移");
                ReplayCatalog.copy(sqlite, target);
                FrameDelivery.copy(sqlite, target, existing == 0);
                ReportSchema.copy(sqlite, target);
                return total;
            });
        }
    }

    private static void verifyRow(ResultSet row, Connection target, boolean insert) throws SQLException {
        String id = row.getString("id");
        String replay = row.getString("replay_id");
        long at = row.getLong("at_ms"), queued = row.getLong("queued_at");
        String state = row.getString("state"), error = row.getString("error");
        if ("RUNNING".equals(state)) state = "QUEUED";
        byte[] png = row.getBytes("png");
        if (insert) {
            update(target, "INSERT INTO frame_jobs(id,replay_id,at_ms,state,queued_at,error,png) VALUES(?,?,?,?,?,?,?)",
                    id, replay, at, state, queued, error, png);
        }
        try (var check = bind(target, "SELECT replay_id,at_ms,state,queued_at,error,png FROM frame_jobs WHERE id=? FOR UPDATE", id);
             var r = check.executeQuery()) {
            if (!r.next() || !replay.equals(r.getString(1)) || at != r.getLong(2)
                    || !state.equals(r.getString(3)) || queued != r.getLong(4)
                    || !Objects.equals(error, r.getString(5)) || !Arrays.equals(png, r.getBytes(6))) {
                throw new IllegalStateException("目标库冲突或校验失败，取消迁移 " + id);
            }
        }
    }
}
