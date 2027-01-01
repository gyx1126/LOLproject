package local.lolproject.replay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import static local.lolproject.replay.MysqlQueue.*;

final class MysqlFrameJobStore implements FrameJobStore, CatalogDatabase {
    private static final String SELECT = "SELECT id,replay_id,at_ms,state,error FROM frame_jobs WHERE ";
    private static final String OWNER = " WHERE id=? AND state='RUNNING' AND token=? AND lease_until>UTC_TIMESTAMP(6)";
    private final DataSource pool;

    final FrameOutbox outbox;

    MysqlFrameJobStore(DataSource pool) { this(pool, false); }

    MysqlFrameJobStore(DataSource pool, boolean rabbit) {
        this.pool = pool;
        this.outbox = rabbit ? new FrameOutbox(pool) : null;
    }

    String reportGeneration() {
        try (var c = pool.getConnection(); var s = c.createStatement();
             var rows = s.executeQuery("SELECT token FROM report_generation WHERE id=1")) {
            if (!rows.next()) throw new IllegalStateException("缺少报告版本");
            return rows.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException("报告版本读取失败", e);
        }
    }

    @Override
    public <T> T catalog(boolean write, Work<T> work) {
        return transaction(pool, c -> {
            if (write) lockSubmissions(c);
            return work.run(c);
        });
    }

    @Override
    public Optional<FrameJob> submit(UUID replayId, long atMs, int pendingLimit) {
        return transaction(pool, c -> {
            lockSubmissions(c);
            var existing = job(c, "replay_id=? AND at_ms=? FOR UPDATE", replayId, atMs);
            if (existing.isPresent() && existing.get().state() != FrameJob.State.FAILED) return existing;
            try (var s = c.createStatement(); var count = s.executeQuery(
                    "SELECT COUNT(*) FROM frame_jobs WHERE state IN ('QUEUED','RUNNING')")) {
                count.next();
                if (count.getLong(1) >= pendingLimit) return Optional.empty();
            }
            UUID id = existing.map(FrameJob::id).orElseGet(UUID::randomUUID);
            if (existing.isEmpty()) {
                update(c, "INSERT INTO frame_jobs(id,replay_id,at_ms,state,queued_at) VALUES(?,?,?,'QUEUED',?)",
                        id, replayId, atMs, System.currentTimeMillis());
            } else {
                FrameDelivery.clear(c, id);
                update(c, "UPDATE frame_jobs SET state='QUEUED',error=NULL,queued_at=? WHERE id=?",
                        System.currentTimeMillis(), id);
            }
            if (outbox != null) FrameOutbox.enqueue(c, id, false, System.currentTimeMillis());
            return Optional.of(new FrameJob(id, replayId, atMs, FrameJob.State.QUEUED, null));
        });
    }

    @Override
    public Optional<Claim> claimNext() {
        return transaction(pool, c -> {
            var next = job(c, "state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6) "
                    + "ORDER BY lease_until LIMIT 1 FOR UPDATE SKIP LOCKED");
            if (next.isEmpty()) next = job(c, "state='QUEUED' AND queued_at<=? ORDER BY queued_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",
                    System.currentTimeMillis());
            if (next.isEmpty()) return Optional.empty();
            update(c, "DELETE FROM frame_outbox WHERE active_job=?", next.get().id());
            return take(c, next.get());
        });
    }

    Optional<Claim> claim(UUID id, UUID event) {
        return transaction(pool, c -> {
            var row = job(c, "id=? AND ((state='QUEUED' AND queued_at<=?) OR "
                    + "(state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6))) FOR UPDATE", id, System.currentTimeMillis());
            if (row.isEmpty() || update(c, "DELETE FROM frame_outbox WHERE active_job=? AND event_id=?", id, event) != 1)
                return Optional.empty();
            return take(c, row.get());
        });
    }

    private Optional<Claim> take(Connection c, FrameJob row) throws SQLException {
        UUID token = FrameDelivery.receive(c, row.id(), true);
        if (token == null) {
            if (outbox != null) FrameOutbox.enqueue(c, row.id(), true, System.currentTimeMillis());
            return Optional.empty();
        }
        int seconds = outbox == null ? 90 : RabbitLease.SECONDS;
        update(c, "UPDATE frame_jobs SET state='RUNNING',token=?,lease_until=UTC_TIMESTAMP(6)+INTERVAL ? SECOND "
                + "WHERE id=?", token, seconds, row.id());
        return Optional.of(new Claim(new FrameJob(row.id(), row.replayId(), row.atMs(),
                FrameJob.State.RUNNING, null), token));
    }

    boolean renew(Claim claim) {
        return transaction(pool, c -> update(c, "UPDATE frame_jobs SET lease_until=UTC_TIMESTAMP(6)+INTERVAL ? SECOND"
                + OWNER, RabbitLease.SECONDS, claim.job().id(), claim.token()) == 1);
    }

    @Override
    public boolean complete(Claim claim, byte[] png) {
        return transaction(pool, c -> {
            boolean saved = update(c, "UPDATE frame_jobs SET state='SUCCEEDED',png=?,token=NULL,lease_until=NULL" + OWNER,
                    png, claim.job().id(), claim.token()) == 1;
            if (saved) FrameDelivery.clear(c, claim.job().id());
            return saved;
        });
    }

    @Override
    public void reject(Claim claim, String message, boolean transientError) {
        transaction(pool, c -> {
            if (FrameDelivery.reject(c, claim, message, transientError, OWNER, true) && outbox != null) {
                var id = claim.job().id();
                try (var s = bind(c, "SELECT state,queued_at FROM frame_jobs WHERE id=?", id); var r = s.executeQuery()) {
                    r.next();
                    boolean dead = r.getString(1).equals("FAILED");
                    FrameOutbox.enqueue(c, id, dead, dead ? System.currentTimeMillis() : r.getLong(2));
                }
            }
            return null;
        });
    }

    @Override
    public FrameDelivery.Status status(int capacity) {
        return transaction(pool, c -> FrameDelivery.status(c, capacity));
    }

    @Override
    public Optional<FrameJob> find(UUID id) {
        return transaction(pool, c -> job(c, "id=?", id));
    }

    @Override
    public Optional<byte[]> result(UUID id) {
        return transaction(pool, c -> {
            try (var s = bind(c, "SELECT png FROM frame_jobs WHERE id=? AND state='SUCCEEDED'", id);
                 var rows = s.executeQuery()) {
                return rows.next() ? Optional.of(rows.getBytes(1)) : Optional.empty();
            }
        });
    }

    private static Optional<FrameJob> job(Connection c, String where, Object... args) throws SQLException {
        try (var s = bind(c, SELECT + where, args); var rows = s.executeQuery()) {
            if (!rows.next()) return Optional.empty();
            return Optional.of(new FrameJob(UUID.fromString(rows.getString(1)), UUID.fromString(rows.getString(2)),
                    rows.getLong(3), FrameJob.State.valueOf(rows.getString(4)), rows.getString(5)));
        }
    }
}
