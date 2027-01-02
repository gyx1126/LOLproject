package local.lolproject.replay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

import static local.lolproject.replay.MysqlQueue.*;
import static local.lolproject.replay.ReportSchema.*;

@Repository
class ReportStore {
    record Snapshot(UUID beforeJobId, UUID afterJobId, TradeAgent.Context context,
                    TradeAgent.Report trade, DamageAnalysis.Result damage, GameKnowledge.Advice advice) {
        Snapshot(UUID before, UUID after, TradeAgent.Context context, TradeAgent.Report trade,
                 DamageAnalysis.Result damage) {
            this(before, after, context, trade, damage, null);
        }
    }
    record Summary(UUID id, UUID replayId, long createdAt, String hero, String opponent,
                   String cause, long startMs, long endMs) {}
    record Detail(Summary summary, Snapshot snapshot) {}
    record Page(long total, List<Summary> items) {}
    record Filter(String hero, String opponent, String cause, Long from, Long until) {}
    record Query(String count, String list, List<Object> args) {}

    private final CatalogDatabase database;
    private final ObjectMapper json;

    ReportStore(CatalogDatabase database, ObjectMapper json) {
        this.database = database;
        this.json = json;
    }

    UUID save(UUID replayId, Snapshot snapshot) throws JsonProcessingException {
        var id = UUID.randomUUID();
        String body = json.writeValueAsString(snapshot);
        database.catalog(true, c -> {
            insert(c, id, replayId, snapshot, body, database instanceof MysqlFrameJobStore);
            return null;
        });
        return id;
    }

    static void insert(java.sql.Connection c, UUID id, UUID replayId, Snapshot snapshot, String body,
                       boolean mysql) throws SQLException {
        var review = snapshot.trade().review();
        update(c, INSERT, id, replayId, System.currentTimeMillis(),
                snapshot.context().hero(), snapshot.context().opponent(), snapshot.damage().cause(),
                review.before().atMs(), review.after().atMs(), body);
        if (mysql) invalidate(c);
    }

    Optional<Detail> find(UUID id) {
        return database.catalog(false, c -> {
            try (var s = bind(c, "SELECT " + COLUMNS + " FROM replay_reports WHERE id=?", id);
                 var r = s.executeQuery()) {
                if (!r.next()) return Optional.empty();
                return Optional.of(new Detail(summary(r), json.readValue(r.getString("snapshot"), Snapshot.class)));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("报告格式无法读取", e);
            }
        });
    }

    List<Summary> recentForReplay(UUID replayId) {
        return database.catalog(false, c -> {
            var items = new ArrayList<Summary>();
            try (var s = bind(c, "SELECT " + SUMMARY + " FROM replay_reports WHERE replay_id=?"
                    + " ORDER BY created_at DESC,id DESC LIMIT 3", replayId); var rows = s.executeQuery()) {
                while (rows.next()) items.add(summary(rows));
            }
            return List.copyOf(items);
        });
    }

    static Query query(Filter f) {
        var terms = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (!f.hero().isEmpty()) { terms.add("hero=?"); args.add(f.hero()); }
        if (!f.opponent().isEmpty()) { terms.add("opponent=?"); args.add(f.opponent()); }
        if (!f.cause().isEmpty()) { terms.add("cause=?"); args.add(f.cause()); }
        if (f.from() != null) { terms.add("created_at>=?"); args.add(f.from()); }
        if (f.until() != null) { terms.add("created_at<?"); args.add(f.until()); }
        String suffix = " FROM replay_reports" + (terms.isEmpty() ? "" : " WHERE " + String.join(" AND ", terms));
        return new Query("SELECT COUNT(*)" + suffix, "SELECT " + SUMMARY + suffix
                + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", List.copyOf(args));
    }

    Page search(Filter filter, int page, int size) {
        Query q = query(filter);
        return database.catalog(false, c -> {
            long total;
            try (var s = bind(c, q.count(), q.args().toArray()); var rows = s.executeQuery()) {
                rows.next();
                total = rows.getLong(1);
            }
            var items = new ArrayList<Summary>();
            var args = new ArrayList<>(q.args());
            args.add(size);
            args.add((long) (page - 1) * size);
            try (var s = bind(c, q.list(), args.toArray()); var rows = s.executeQuery()) {
                while (rows.next()) items.add(summary(rows));
            }
            return new Page(total, items);
        });
    }

    private static Summary summary(ResultSet r) throws SQLException {
        return new Summary(UUID.fromString(r.getString("id")), UUID.fromString(r.getString("replay_id")),
                r.getLong("created_at"), r.getString("hero"), r.getString("opponent"), r.getString("cause"),
                r.getLong("start_ms"), r.getLong("end_ms"));
    }
}
