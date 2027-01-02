package local.lolproject.replay;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "replay.store", havingValue = "sqlite", matchIfMissing = true)
class SqliteFrameJobStore implements FrameJobStore, CatalogDatabase, AutoCloseable {
    private static final String METADATA = "id, replay_id, at_ms, state, error";
    private static final String OWNER = " WHERE id=? AND state='RUNNING' AND EXISTS "
            + "(SELECT 1 FROM frame_delivery WHERE job_id=frame_jobs.id AND receipt=?)";
    private final FileLock ownership;
    private final Connection connection;

    SqliteFrameJobStore(@Value("${replay.jobs-database:${replay.directory}/frame-jobs.sqlite3}") String database)
            throws IOException, SQLException {
        Path file = Path.of(database).toAbsolutePath().normalize();
        Path directory = Files.createDirectories(file.getParent()).toRealPath();
        file = directory.resolve(file.getFileName());
        ownership = lock(file.resolveSibling(file.getFileName() + ".lock"));
        try {
            Connection opened = DriverManager.getConnection("jdbc:sqlite:" + file);
            try {
                initialize(opened);
            } catch (SQLException failure) {
                try {
                    opened.close();
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            connection = opened;
        } catch (SQLException | RuntimeException failure) {
            try {
                ownership.channel().close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    static FileLock lock(Path path) throws IOException {
        FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock acquired = channel.tryLock();
            if (acquired == null) {
                throw new IOException("抽帧数据库已由另一个服务实例打开。");
            }
            return acquired;
        } catch (IOException | OverlappingFileLockException failure) {
            try {
                channel.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw new IOException("无法独占抽帧数据库，请检查文件权限或正在运行的服务。", failure);
        }
    }

    private static void initialize(Connection opened) throws SQLException {
        try (var statement = opened.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS frame_jobs (
                        id TEXT PRIMARY KEY,
                        replay_id TEXT NOT NULL,
                        at_ms INTEGER NOT NULL CHECK (at_ms >= 0),
                        state TEXT NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
                        queued_at INTEGER NOT NULL,
                        error TEXT,
                        png BLOB,
                        UNIQUE (replay_id, at_ms),
                        CHECK ((state = 'SUCCEEDED') = (png IS NOT NULL))
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS frame_jobs_queue ON frame_jobs (state, queued_at)");
            ReplayCatalog.create(opened, false);
            MatchRunStore.create(opened, false);
            FrameDelivery.create(opened, false);
            ReportSchema.create(opened, false);
            // The exclusive process lock guarantees every leftover RUNNING entry has lost its worker.
            statement.executeUpdate("UPDATE frame_jobs SET state = 'QUEUED' WHERE state = 'RUNNING'");
        }
    }

    @Override
    public synchronized <T> T catalog(boolean write, MysqlQueue.Work<T> work) {
        try {
            return work.run(connection);
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    @Override
    public synchronized Optional<FrameJob> submit(UUID replayId, long atMs, int pendingLimit) {
        return write(c -> {
            int changed = execute("""
                INSERT INTO frame_jobs (id, replay_id, at_ms, state, queued_at)
                SELECT ?, ?, ?, 'QUEUED', ?
                WHERE (SELECT count(*) FROM frame_jobs WHERE state IN ('QUEUED', 'RUNNING')) < ?
                ON CONFLICT(replay_id, at_ms) DO UPDATE
                    SET state = 'QUEUED', queued_at = excluded.queued_at, error = NULL
                    WHERE frame_jobs.state = 'FAILED'
                """, UUID.randomUUID().toString(), replayId.toString(), atMs, System.currentTimeMillis(), pendingLimit);
            var job = readJob("SELECT " + METADATA + " FROM frame_jobs WHERE replay_id = ? AND at_ms = ? AND state <> 'FAILED'",
                    replayId.toString(), atMs);
            if (changed == 1) FrameDelivery.clear(c, job.orElseThrow().id());
            return job;
        });
    }

    synchronized <T> T write(MysqlQueue.Work<T> work) {
        try {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw storageFailure(e);
        }
    }

    @Override
    public synchronized Optional<FrameJob> find(UUID id) {
        return readJob("SELECT " + METADATA + " FROM frame_jobs WHERE id = ?", id.toString());
    }

    @Override
    public synchronized Optional<Claim> claimNext() {
        return write(c -> {
            var next = readJob("""
                    UPDATE frame_jobs SET state = 'RUNNING'
                    WHERE id = (
                        SELECT id FROM frame_jobs WHERE state = 'QUEUED' AND queued_at <= ?
                        ORDER BY queued_at, rowid LIMIT 1
                    ) AND state = 'QUEUED'
                    RETURNING
                    """ + METADATA, System.currentTimeMillis());
            if (next.isEmpty()) return Optional.empty();
            UUID receipt = FrameDelivery.receive(c, next.get().id(), false);
            return receipt == null ? Optional.empty() : Optional.of(new Claim(next.get(), receipt));
        });
    }

    @Override
    public synchronized boolean complete(Claim claim, byte[] png) {
        return write(c -> {
            boolean saved = MysqlQueue.update(c, "UPDATE frame_jobs SET state='SUCCEEDED',png=?" + OWNER,
                    png, claim.job().id(), claim.token()) == 1;
            if (saved) FrameDelivery.clear(c, claim.job().id());
            return saved;
        });
    }

    @Override
    public synchronized void reject(Claim claim, String message, boolean transientError) {
        write(c -> {
            FrameDelivery.reject(c, claim, message, transientError, OWNER, false);
            return null;
        });
    }

    @Override
    public synchronized FrameDelivery.Status status(int capacity) {
        return catalog(false, c -> FrameDelivery.status(c, capacity));
    }

    @Override
    public synchronized Optional<byte[]> result(UUID id) {
        try (PreparedStatement statement = prepare("SELECT png FROM frame_jobs WHERE id = ? AND state = 'SUCCEEDED'",
                id.toString()); ResultSet rows = statement.executeQuery()) {
            return rows.next() ? Optional.of(rows.getBytes("png")) : Optional.empty();
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    private Optional<FrameJob> readJob(String sql, Object... arguments) {
        try (PreparedStatement statement = prepare(sql, arguments); ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) {
                return Optional.empty();
            }
            return Optional.of(new FrameJob(UUID.fromString(rows.getString("id")), UUID.fromString(rows.getString("replay_id")),
                    rows.getLong("at_ms"), FrameJob.State.valueOf(rows.getString("state")), rows.getString("error")));
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    private int execute(String sql, Object... arguments) {
        try (PreparedStatement statement = prepare(sql, arguments)) {
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    private PreparedStatement prepare(String sql, Object... arguments) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int index = 0; index < arguments.length; index++) {
                statement.setObject(index + 1, arguments[index]);
            }
            return statement;
        } catch (SQLException failure) {
            try {
                statement.close();
            } catch (SQLException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private IllegalStateException storageFailure(SQLException cause) {
        return new IllegalStateException("无法读取或写入抽帧数据库。", cause);
    }

    @Override
    @PreDestroy
    public synchronized void close() throws SQLException, IOException {
        try (FileChannel channel = ownership.channel()) {
            connection.close();
        }
    }
}
