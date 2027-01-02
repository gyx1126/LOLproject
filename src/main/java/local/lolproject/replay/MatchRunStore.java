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
    private final java.util.concurrent.ScheduledExecutorService timer =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private final UUID owner = UUID.randomUUID();

    MatchRunStore(CatalogDatabase db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        if (db instanceof MysqlFrameJobStore) {
            timer.scheduleWithFixedDelay(() -> {
                try { heartbeat(); }
                catch (RuntimeException failure) {
                    org.slf4j.LoggerFactory.getLogger(MatchRunStore.class).warn("整局任务心跳失败", failure);
                }
            }, 0, 15, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @jakarta.annotation.PreDestroy
    void close() { timer.shutdownNow(); }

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
            if (!mysql) {
                s.execute("CREATE INDEX IF NOT EXISTS match_latest ON match_runs(replay_id,seq)");
                // SQLite initialization already holds the exclusive process lock.
                s.executeUpdate("UPDATE match_runs SET state='FAILED',active_key=NULL,message='服务中断，请重新生成。' WHERE active_key IS NOT NULL");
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

    Status submit(Input input, UUID proposed, boolean capacity, boolean immediate) {
        String parameters = encode(input);
        String key = digest(parameters);
        return db.catalog(true, c -> {
            var active = read(c, "active_key=?", key);
            if (active != null) return active;
            if (!capacity) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "整局任务已满");
            String state = immediate ? "RUNNING" : "QUEUED";
            String message = immediate ? "正在准备整局复盘…" : "等待前面的复盘完成…";
            update(c, "INSERT INTO match_runs(run_id,replay_id,active_key,owner_id,heartbeat,parameters,state,message)"
                    + " VALUES(?,?,?,?,?,?,?,?)", proposed, input.replayId(), key, owner,
                    System.currentTimeMillis(), parameters, state, message);
            return new Status(input.replayId(), state, null, message, proposed);
        });
    }

    boolean save(UUID run, String state, MatchScanner.Progress progress, String message) {
        boolean active = state.equals("RUNNING");
        String value = progress == null ? null : encode(progress);
        return db.catalog(true, c -> update(c, "UPDATE match_runs SET state=?,progress_json=?,message=?"
                + (active ? "" : ",active_key=NULL")
                + " WHERE run_id=? AND owner_id=? AND active_key IS NOT NULL",
                state, value, message, run, owner) == 1);
    }

    Status stop(UUID replay, UUID run) {
        return db.catalog(true, c -> {
            if (update(c, "UPDATE match_runs SET state='STOPPED',active_key=NULL,message='已停止，已保存报告仍可查看。'"
                    + " WHERE replay_id=? AND run_id=? AND active_key IS NOT NULL", replay, run) != 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已结束或不存在");
            return read(c, "run_id=?", run);
        });
    }

    void heartbeat() {
        db.catalog(true, c -> {
            long now = System.currentTimeMillis();
            update(c, "UPDATE match_runs SET state='FAILED',active_key=NULL,message='服务中断，请重新生成。'"
                    + " WHERE active_key IS NOT NULL AND heartbeat<?", now - 90000);
            return update(c, "UPDATE match_runs SET heartbeat=? WHERE owner_id=? AND active_key IS NOT NULL",
                    now, owner);
        });
    }

    void interruptAll() {
        db.catalog(true, c -> update(c, "UPDATE match_runs SET state='FAILED',active_key=NULL,message='服务中断，请重新生成。'"
                + " WHERE owner_id=? AND active_key IS NOT NULL", owner));
    }
}
