package local.lolproject.replay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static local.lolproject.replay.MysqlQueue.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in reproducible MySQL benchmark. Never change indexes on an existing user table. */
class ReportQueryIT {
    private static final long DAY = 86400000L;
    private static final long END = 1800000000000L;
    private static final int ROWS = 30000;

    @Test void explainAndCompare() throws Exception {
        try (var pool = MysqlQueue.pool(); var c = pool.getConnection()) {
            try (var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT DATABASE(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
                assertTrue(r.next());
                assertTrue(r.getString(1).endsWith("_test"));
                assertEquals(0, r.getLong(2), "Use an empty test database");
            }
            ReportSchema.create(c, true);
            seed(c);
            try (var s = c.createStatement()) { s.execute("ANALYZE TABLE replay_reports"); }
            compare(c, "hero", new ReportStore.Filter("H42", "", "", null, null));
            compare(c, "time", new ReportStore.Filter("", "", "", END - DAY, END));
            compare(c, "cause", new ReportStore.Filter("", "", "疑似小兵攻击", END - 7 * DAY, END));
            compare(c, "combined", new ReportStore.Filter("H42", "", "疑似小兵攻击", END - 60 * DAY, END));
        }
    }

    private void seed(Connection c) throws SQLException {
        var random = new Random(42);
        String[] causes = {"疑似小兵攻击", "疑似防御塔攻击", "疑似英雄攻击或技能", "未知", "未知"};
        c.setAutoCommit(false);
        try (var s = c.prepareStatement(ReportSchema.INSERT)) {
            for (int i = 1; i <= ROWS; i++) {
                s.setString(1, new UUID(0, i).toString());
                s.setString(2, new UUID(1, i / 30).toString());
                s.setLong(3, END - (long) i * 90 * DAY / ROWS);
                s.setString(4, "H" + random.nextInt(100));
                s.setString(5, "H" + random.nextInt(100));
                s.setString(6, causes[random.nextInt(causes.length)]);
                s.setLong(7, i * 1000L);
                s.setLong(8, i * 1000L + 1500);
                s.setString(9, "{\"synthetic\":\"" + "x".repeat(512) + "\"}");
                s.addBatch();
                if (i % 500 == 0) s.executeBatch();
            }
            c.commit();
        } finally {
            c.rollback();
            c.setAutoCommit(true);
        }
    }

    private void compare(Connection c, String scene, ReportStore.Filter filter) throws SQLException {
        var normal = ReportStore.query(filter);
        String ignored = " FROM replay_reports IGNORE INDEX (report_hero,report_opponent,report_time,report_cause)";
        var scan = new ReportStore.Query(normal.count().replace(" FROM replay_reports", ignored),
                normal.list().replace(" FROM replay_reports", ignored), normal.args());
        var queries = List.of(scan, normal);
        long[][] nanos = new long[2][20];
        var expected = request(c, normal);
        assertTrue(expected.size() > 1);
        for (var q : queries) {
            for (var sql : List.of(q.count(), q.list())) {
                try (var s = bind(c, "EXPLAIN " + sql, params(q, sql)); var r = s.executeQuery()) {
                    assertTrue(r.next());
                    System.out.printf("PLAN %s %s %s type=%s key=%s rows=%d extra=%s%n", scene,
                            q == scan ? "scan" : "indexed", sql.equals(q.count()) ? "count" : "list",
                            r.getString("type"), r.getString("key"), r.getLong("rows"), r.getString("Extra"));
                }
            }
        }
        // Warm both plans and alternate which goes first. Include reading all returned columns.
        for (int i = -3; i < 20; i++) {
            for (int j = 0; j < 2; j++) {
                int index = (i + j) & 1;
                long start = System.nanoTime();
                var rows = request(c, queries.get(index));
                long elapsed = System.nanoTime() - start;
                assertEquals(expected, rows);
                if (i >= 0) nanos[index][i] = elapsed;
            }
        }
        for (int i = 0; i < 2; i++) {
            Arrays.sort(nanos[i]);
            System.out.printf(Locale.ROOT, "TIMING %s %s hits=%s median=%.3f p95=%.3f ms%n", scene,
                    i == 0 ? "scan" : "indexed", expected.getFirst(), (nanos[i][9]+nanos[i][10])/2e6, nanos[i][18]/1e6);
        }
    }

    private Object[] params(ReportStore.Query query, String sql) {
        var args = new ArrayList<>(query.args());
        if (sql.equals(query.list())) { args.add(5); args.add(0); }
        return args.toArray();
    }

    private List<String> request(Connection c, ReportStore.Query query) throws SQLException {
        var result = new ArrayList<String>();
        for (String sql : List.of(query.count(), query.list())) {
            try (var s = bind(c, sql, params(query, sql)); var r = s.executeQuery()) {
                int columns = r.getMetaData().getColumnCount();
                while (r.next()) for (int i = 1; i <= columns; i++) result.add(r.getString(i));
            }
        }
        return result;
    }
}
