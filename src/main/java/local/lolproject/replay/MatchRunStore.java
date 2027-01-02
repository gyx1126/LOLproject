package local.lolproject.replay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.*;
import java.util.*;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import static local.lolproject.replay.MysqlQueue.*;

@Repository
class MatchRunStore {
    record Input(UUID replayId, TradeAgent.Context context, String focus) {}
    record Status(UUID replayId, String state, MatchScanner.Progress progress, String message, UUID runId) {}
    private final CatalogDatabase db;
    private final ObjectMapper json;
    record Lease(UUID run, UUID token, Input input, MatchScanner.Progress progress, List<MatchScanner.Window> plan) {}
    private static final long TTL = 15000;
    private final boolean mysql;
    private final TokenBucket submissions = new TokenBucket(4, 5_000_000_000L, System::nanoTime);

    MatchRunStore(CatalogDatabase db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        mysql = db instanceof MysqlFrameJobStore;
    }

    private <T> T write(MysqlQueue.Work<T> work) {
        return db instanceof SqliteFrameJobStore sqlite ? sqlite.write(work) : db.catalog(true, work);
    }

    static void create(Connection c, boolean mysql) throws SQLException {
        String key = mysql ? "BIGINT PRIMARY KEY AUTO_INCREMENT" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        try (var s = c.createStatement()) {
            s.execute("""
                CREATE TABLE IF NOT EXISTS match_runs (
                  seq %s, run_id CHAR(36) NOT NULL UNIQUE, replay_id CHAR(36) NOT NULL,
                  active_key CHAR(64) UNIQUE, owner_id CHAR(36) NOT NULL, heartbeat BIGINT NOT NULL,
                  parameters TEXT NOT NULL, state VARCHAR(16) NOT NULL, progress_json TEXT,
                  message TEXT NOT NULL %s
                ) %s
                """.formatted(key, mysql ? ", INDEX match_latest(replay_id,seq)" : "",
                        mysql ? "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : ""));
            s.execute("CREATE TABLE IF NOT EXISTS match_plans (run_id CHAR(36) PRIMARY KEY,"
                    + " windows_json TEXT NOT NULL, completed INT NOT NULL)" + (mysql ? " ENGINE=InnoDB" : ""));
            if (!mysql) {
                s.execute("CREATE INDEX IF NOT EXISTS match_latest ON match_runs(replay_id,seq)");
                // SQLite initialization already holds the exclusive process lock.
                s.executeUpdate("UPDATE match_runs SET state='QUEUED',heartbeat=0,message='等待恢复' WHERE active_key IS NOT NULL");
            }
        }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException error) { throw new IllegalStateException(error); }
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private Status read(Connection c, String where, Object... args) throws SQLException {
        try (var s = bind(c, "SELECT * FROM match_runs WHERE " + where, args); var r = s.executeQuery()) {
            if (!r.next()) return null;
            String value = r.getString("progress_json");
            return new Status(UUID.fromString(r.getString("replay_id")), r.getString("state"),
                    value == null ? null : json.readValue(value, MatchScanner.Progress.class),
                    r.getString("message"), UUID.fromString(r.getString("run_id")));
        } catch (JsonProcessingException e) { throw new SQLException("进度读取失败", e); }
    }

    Status find(UUID replay, UUID run) {
        return db.catalog(false, c -> run == null
                ? read(c, "replay_id=? ORDER BY seq DESC LIMIT 1", replay)
                : read(c, "replay_id=? AND run_id=?", replay, run));
    }

    Status submit(Input input, UUID proposed) {
        String parameters = encode(input);
        String key = digest(parameters);
        return write(c -> {
            var active = read(c, "active_key=?", key);
            if (active != null) return active;
            try (var s = c.createStatement(); var rows = s.executeQuery(
                    "SELECT COUNT(*) FROM match_runs WHERE active_key IS NOT NULL")) {
                if (rows.next() && rows.getInt(1) >= 9)
                    throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "整局任务已满");
            }
            if (!submissions.take())
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "复盘提交过快，请在 5 秒后重试。");
            update(c, "INSERT INTO match_runs(run_id,replay_id,active_key,owner_id,heartbeat,parameters,state,message)"
                    + " VALUES(?,?,?,?,0,?,'QUEUED','等待复盘…')", proposed, input.replayId(), key, proposed, parameters);
            return new Status(input.replayId(), "QUEUED", null, "等待复盘…", proposed);
        });
    }

    private long now(Connection c) throws SQLException {
        if (!mysql) return System.currentTimeMillis();
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT UNIX_TIMESTAMP(NOW(3))*1000")) {
            r.next();
            return r.getLong(1);
        }
    }

    Lease claim() {
        return write(c -> {
            long time = now(c);
            var status = read(c, "active_key IS NOT NULL AND (state='QUEUED' OR heartbeat<=?) ORDER BY seq LIMIT 1",
                    time - TTL);
            if (status == null) return null;
            UUID run = status.runId(), token = UUID.randomUUID();
            try (var s = bind(c, "SELECT parameters,windows_json,completed FROM match_runs LEFT JOIN match_plans"
                    + " USING(run_id) WHERE run_id=?", run); var r = s.executeQuery()) {
                if (!r.next()) throw new SQLException("任务不存在");
                Input input = json.readValue(r.getString(1), Input.class);
                String raw = r.getString(2);
                var plan = raw == null ? null : List.of(json.readValue(raw, MatchScanner.Window[].class));
                int count = status.progress() == null ? 0 : status.progress().segments().size();
                if (count != r.getInt(3) || (plan != null && (status.progress() == null || count > plan.size()))) {
                    update(c, "UPDATE match_runs SET active_key=NULL,state='FAILED',message='缺少一致的检查点，请重新生成。' WHERE run_id=?", run);
                    return null;
                }
                update(c, "UPDATE match_runs SET owner_id=?,heartbeat=?,state='RUNNING',message='正在复盘…' WHERE run_id=?",
                        token, time, run);
                return new Lease(run, token, input, status.progress(), plan);
            } catch (JsonProcessingException bad) { throw new SQLException(bad); }
        });
    }

    private static final String GUARD = " WHERE run_id=? AND owner_id=? AND state='RUNNING' AND active_key IS NOT NULL AND heartbeat>?";

    boolean renew(Lease lease) {
        return write(c -> {
            long time = now(c);
            return update(c, "UPDATE match_runs SET heartbeat=?" + GUARD,
                    time, lease.run(), lease.token(), time - TTL) == 1;
        });
    }

    private void guard(Connection c, Lease lease, String state, MatchScanner.Progress progress, String message) throws SQLException {
        String value = progress == null ? null : encode(progress);
        if (update(c, "UPDATE match_runs SET state=?,progress_json=COALESCE(?,progress_json),message=?"
                + (state.equals("RUNNING") ? "" : ",active_key=NULL") + GUARD,
                state, value, message, lease.run(), lease.token(), now(c) - TTL) != 1)
            throw new java.util.concurrent.CancellationException();
    }

    void save(Lease lease, String state, MatchScanner.Progress progress, String message) {
        write(c -> { guard(c, lease, state, progress, message); return null; });
    }

    void plan(Lease lease, List<MatchScanner.Window> windows, MatchScanner.Progress progress) {
        write(c -> {
            guard(c, lease, "RUNNING", progress, "已保存选段计划");
            return update(c, "INSERT INTO match_plans(run_id,windows_json,completed) VALUES(?,?,0)",
                    lease.run(), encode(windows));
        });
    }

    void commit(Lease lease, int index, MatchScanner.Progress progress, ReportStore.Snapshot snapshot, UUID report) {
        write(c -> {
            guard(c, lease, "RUNNING", progress, "已保存片段");
            if (progress.segments().size() != index + 1 ||
                    update(c, "UPDATE match_plans SET completed=completed+1 WHERE run_id=? AND completed=?",
                            lease.run(), index) != 1) throw new java.util.concurrent.CancellationException();
            if (snapshot != null) ReportStore.insert(c, report, lease.input().replayId(), snapshot, encode(snapshot), mysql);
            return null;
        });
    }

    Status stop(UUID replay, UUID run) {
        return write(c -> {
            if (update(c, "UPDATE match_runs SET state='STOPPED',active_key=NULL,message='已停止，已保存报告仍可查看。'"
                    + " WHERE replay_id=? AND run_id=? AND active_key IS NOT NULL", replay, run) != 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已结束或不存在");
            return read(c, "run_id=?", run);
        });
    }

}
