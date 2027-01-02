package local.lolproject.replay;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "replay.store", havingValue = "mysql")
class MysqlQueue {
    @Bean(destroyMethod = "close")
    static HikariDataSource pool() {
        var config = new HikariConfig();
        String url = required("REPLAY_MYSQL_URL");
        if (!url.startsWith("jdbc:mysql://")) throw new IllegalArgumentException("需要 MySQL JDBC 地址");
        config.setJdbcUrl(url);
        config.setUsername(required("REPLAY_MYSQL_USER"));
        config.setPassword(required("REPLAY_MYSQL_PASSWORD"));
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5000);
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        return new HikariDataSource(config);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少环境变量 " + name);
        return value;
    }

    @Bean
    MysqlFrameJobStore mysqlJobs(HikariDataSource pool, RabbitSettings settings) throws SQLException {
        initialize(pool);
        return new MysqlFrameJobStore(pool, settings.enabled());
    }

    static void initialize(DataSource pool) throws SQLException {
        try (var c = pool.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS frame_queue_gate (id INT PRIMARY KEY) ENGINE=InnoDB");
            s.execute("INSERT IGNORE INTO frame_queue_gate VALUES (1)");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS frame_jobs (
                        id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
                        replay_id CHAR(36) CHARACTER SET ascii NOT NULL,
                        at_ms BIGINT NOT NULL CHECK (at_ms >= 0),
                        state ENUM('QUEUED','RUNNING','SUCCEEDED','FAILED') NOT NULL,
                        queued_at BIGINT NOT NULL,
                        error TEXT,
                        png LONGBLOB,
                        token CHAR(36) CHARACTER SET ascii,
                        lease_until DATETIME(6),
                        UNIQUE KEY replay_frame (replay_id, at_ms),
                        KEY pending (state, queued_at, id),
                        KEY expiry (state, lease_until),
                        CHECK ((state = 'SUCCEEDED') = (png IS NOT NULL)),
                        CHECK ((state = 'RUNNING') = (token IS NOT NULL)),
                        CHECK ((state = 'RUNNING') = (lease_until IS NOT NULL))
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                    """);
            ReplayCatalog.create(c, true);
            MatchRunStore.create(c, true);
            FrameDelivery.create(c, true);
            FrameOutbox.create(c);
            ReportSchema.create(c, true);
        }
    }

    interface Work<T> { T run(Connection c) throws SQLException; }

    static <T> T transaction(DataSource pool, Work<T> work) {
        try (var c = pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("MySQL 抽帧任务事务失败", e);
        }
    }

    static void lockSubmissions(Connection c) throws SQLException {
        try (var s = c.createStatement(); var rows = s.executeQuery(
                "SELECT id FROM frame_queue_gate WHERE id=1 FOR UPDATE")) {
            if (!rows.next()) throw new SQLException("缺少入队锁记录");
        }
    }

    static PreparedStatement bind(Connection c, String sql, Object... args) throws SQLException {
        var s = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) {
                s.setObject(i + 1, args[i] instanceof UUID uuid ? uuid.toString() : args[i]);
            }
            return s;
        } catch (SQLException e) {
            s.close();
            throw e;
        }
    }

    static int update(Connection c, String sql, Object... args) throws SQLException {
        try (var s = bind(c, sql, args)) { return s.executeUpdate(); }
    }
}
