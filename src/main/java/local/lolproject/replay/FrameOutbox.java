package local.lolproject.replay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import static local.lolproject.replay.MysqlQueue.*;

/** One outstanding wake-up per job. Terminal notifications have independent event IDs. */
final class FrameOutbox {
    record Event(UUID id, UUID job, boolean dead) {}
    private final DataSource pool;

    FrameOutbox(DataSource pool) { this.pool = pool; }

    static void create(Connection c) throws SQLException {
        update(c, """
                CREATE TABLE IF NOT EXISTS frame_outbox (
                    event_id CHAR(36) PRIMARY KEY, job_id CHAR(36) NOT NULL,
                    active_job CHAR(36) UNIQUE, due BIGINT NOT NULL,
                    confirmed_at BIGINT, INDEX dispatch_due(due,event_id)
                ) ENGINE=InnoDB
                """);
    }

    static void enqueue(Connection c, UUID job, boolean dead, long due) throws SQLException {
        update(c, "INSERT INTO frame_outbox(event_id,job_id,active_job,due) VALUES(?,?,?,?)",
                UUID.randomUUID(), job, dead ? null : job, due);
    }

    // Recover jobs submitted before the mode switch and leases abandoned after receipt.
    void reconcile() {
        transaction(pool, c -> {
            try (var s = bind(c, """
                    SELECT id,queued_at FROM frame_jobs j
                    WHERE (state='QUEUED' OR (state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6)))
                    AND NOT EXISTS (SELECT 1 FROM frame_outbox WHERE active_job=j.id)
                    LIMIT 9 FOR UPDATE SKIP LOCKED
                    """); var r = s.executeQuery()) {
                while (r.next()) enqueue(c, UUID.fromString(r.getString(1)), false, r.getLong(2));
            }
            return null;
        });
    }

    Event reserve() {
        return transaction(pool, c -> {
            long now = System.currentTimeMillis();
            try (var s = bind(c, """
                    SELECT event_id,job_id,active_job FROM frame_outbox WHERE due<=?
                    ORDER BY due,event_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, now); var r = s.executeQuery()) {
                if (!r.next()) return null;
                var event = new Event(UUID.fromString(r.getString(1)), UUID.fromString(r.getString(2)),
                        r.getString(3) == null);
                // Do not hold a transaction while waiting for a broker confirm.
                update(c, "UPDATE frame_outbox SET due=? WHERE event_id=?", now + 10000, event.id());
                return event;
            }
        });
    }

    void confirmed(Event event) {
        transaction(pool, c -> {
            long now = System.currentTimeMillis();
            if (event.dead()) return update(c, "DELETE FROM frame_outbox WHERE event_id=?", event.id());
            // Confirmed but never claimed (e.g. broker restore): send a reminder.
            return update(c, "UPDATE frame_outbox SET confirmed_at=?,due=? WHERE event_id=?",
                    now, now + 60000, event.id());
        });
    }
}
