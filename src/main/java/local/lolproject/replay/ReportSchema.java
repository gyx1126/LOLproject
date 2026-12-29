package local.lolproject.replay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import static local.lolproject.replay.MysqlQueue.*;

final class ReportSchema {
    static final String SUMMARY = "id,replay_id,created_at,hero,opponent,cause,start_ms,end_ms";
    static final String COLUMNS = SUMMARY + ",snapshot";
    static final String INSERT = "INSERT INTO replay_reports (" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?)";
    static final List<String> INDEXES = List.of("report_time(created_at,id)",
            "report_hero(hero,created_at,id)", "report_opponent(opponent,created_at,id)",
            "report_cause(cause,created_at,id)");

    private ReportSchema() {}

    static void create(Connection c, boolean mysql) throws SQLException {
        try (var s = c.createStatement()) {
            String suffix = mysql ? ", INDEX " + String.join(", INDEX ", INDEXES)
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin" : ")";
            s.execute("""
                    CREATE TABLE IF NOT EXISTS replay_reports (
                        id CHAR(36) PRIMARY KEY, replay_id CHAR(36) NOT NULL,
                        created_at BIGINT NOT NULL, hero VARCHAR(64) NOT NULL,
                        opponent VARCHAR(64) NOT NULL, cause VARCHAR(64) NOT NULL,
                        start_ms BIGINT NOT NULL, end_ms BIGINT NOT NULL, snapshot TEXT NOT NULL
                    """ + suffix);
            if (!mysql) {
                for (var index : INDEXES) {
                    s.execute("CREATE INDEX IF NOT EXISTS " + index.replace("(", " ON replay_reports("));
                }
            }
        }
    }

    static void copy(Connection source, Connection target) throws SQLException {
        try (var s = source.createStatement(); var r = s.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='replay_reports'")) {
            if (!r.next()) return;
        }
        try (var s = source.createStatement(); var r = s.executeQuery("SELECT " + COLUMNS + " FROM replay_reports")) {
            while (r.next()) {
                String[] fields = new String[9];
                for (int i = 0; i < fields.length; i++) fields[i] = r.getString(i + 1);
                try (var check = bind(target, "SELECT " + COLUMNS + " FROM replay_reports WHERE id=?", fields[0]);
                     var stored = check.executeQuery()) {
                    if (!stored.next()) {
                        update(target, INSERT, (Object[]) fields);
                    } else {
                        for (int i = 0; i < fields.length; i++) {
                            if (!fields[i].equals(stored.getString(i + 1))) {
                                throw new SQLException("报告内容冲突 " + fields[0]);
                            }
                        }
                    }
                }
            }
        }
    }
}
