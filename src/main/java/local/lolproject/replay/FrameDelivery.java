package local.lolproject.replay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static local.lolproject.replay.MysqlQueue.*;

/** Delivery metadata only. The durable message and its payload reference live in frame_jobs. */
final class FrameDelivery {
    static final int LIMIT = 3;
    record Dead(UUID jobId, UUID replayId, long atMs, String error, int attempts) {}
    record Status(long queued, long delayed, long running, long failed, int capacity, List<Dead> deadLetters) {}

    private FrameDelivery() {}

    static void create(Connection c, boolean mysql) throws SQLException {
        update(c, "CREATE TABLE IF NOT EXISTS frame_delivery (job_id CHAR(36) PRIMARY KEY, "
                + "attempts INT NOT NULL, receipt CHAR(36) NOT NULL)" + (mysql ? " ENGINE=InnoDB" : ""));
    }

    static int attempts(Connection c, UUID id) throws SQLException {
        try (var s = bind(c, "SELECT attempts FROM frame_delivery WHERE job_id=?", id); var r = s.executeQuery()) {
            return r.next() ? r.getInt(1) : 0;
        }
    }

    static void clear(Connection c, UUID id) throws SQLException {
        update(c, "DELETE FROM frame_delivery WHERE job_id=?", id);
    }

    // Called under the job lock, including when recovering an abandoned lease.
    static UUID receive(Connection c, UUID id, boolean mysql) throws SQLException {
        int previous = attempts(c, id);
        if (previous >= LIMIT) {
            update(c, "UPDATE frame_jobs SET state='FAILED',error='连续中断，已停止重试。'"
                    + (mysql ? ",token=NULL,lease_until=NULL" : "") + " WHERE id=?", id);
            return null;
        }
        UUID receipt = UUID.randomUUID();
        if (previous == 0) {
            update(c, "INSERT INTO frame_delivery VALUES(?,1,?)", id, receipt);
        } else {
            update(c, "UPDATE frame_delivery SET attempts=?,receipt=? WHERE job_id=?", previous + 1, receipt, id);
        }
        return receipt;
    }

    static boolean reject(Connection c, FrameJobStore.Claim claim, String error, boolean transientError,
                       String owner, boolean mysql) throws SQLException {
        UUID id = claim.job().id();
        int attempt = attempts(c, id);
        String release = mysql ? ",token=NULL,lease_until=NULL" : "";
        if (transientError && attempt < LIMIT) {
            long due = System.currentTimeMillis() + (attempt == 1 ? 500 : 2000);
            return update(c, "UPDATE frame_jobs SET state='QUEUED',queued_at=?" + release + owner, due, id, claim.token()) == 1;
        } else {
            return update(c, "UPDATE frame_jobs SET state='FAILED',error=?" + release + owner, error, id, claim.token()) == 1;
        }
    }

    static Status status(Connection c, int capacity) throws SQLException {
        long queued = 0, running = 0, delayed = 0, failed = 0;
        try (var s = bind(c, "SELECT state,COUNT(*),SUM(CASE WHEN queued_at>? THEN 1 ELSE 0 END) "
                + "FROM frame_jobs WHERE state IN ('QUEUED','RUNNING','FAILED') GROUP BY state", System.currentTimeMillis());
             var r = s.executeQuery()) {
            while (r.next()) {
                switch (r.getString(1)) {
                    case "QUEUED" -> { queued = r.getLong(2); delayed = r.getLong(3); }
                    case "RUNNING" -> running = r.getLong(2);
                    case "FAILED" -> failed = r.getLong(2);
                }
            }
        }
        List<Dead> dead = new ArrayList<>();
        try (var s = bind(c, "SELECT id,replay_id,at_ms,error,COALESCE(attempts,0) FROM frame_jobs "
                + "LEFT JOIN frame_delivery ON id=job_id WHERE state='FAILED' ORDER BY queued_at DESC,id DESC LIMIT 20");
             var r = s.executeQuery()) {
            while (r.next()) dead.add(new Dead(UUID.fromString(r.getString(1)), UUID.fromString(r.getString(2)),
                    r.getLong(3), r.getString(4), r.getInt(5)));
        }
        return new Status(queued, delayed, running, failed, capacity, dead);
    }

    static void copy(Connection source, Connection target, boolean insert) throws SQLException {
        try (var s = source.createStatement(); var r = s.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='frame_delivery'")) {
            if (!r.next()) return;
        }
        try (var s = source.createStatement(); var rows = s.executeQuery("SELECT job_id,attempts,receipt FROM frame_delivery")) {
            while (rows.next()) {
                UUID id = UUID.fromString(rows.getString(1));
                int n = rows.getInt(2);
                if (insert) update(target, "INSERT INTO frame_delivery VALUES(?,?,?)", id, n, rows.getString(3));
                if (attempts(target, id) != n) throw new SQLException("任务重试次数冲突");
            }
        }
    }
}
