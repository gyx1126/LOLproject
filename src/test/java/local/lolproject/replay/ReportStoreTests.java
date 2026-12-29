package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static local.lolproject.replay.ReportStore.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportStoreTests {
    @TempDir Path dir;

    static Snapshot sample(String hero, String cause) {
        var review = new TradeReview(new TradeReview.Evidence(500, null), new TradeReview.Evidence(1500, null),
                TradeReview.HealthChange.FILL_DROP);
        var trade = new TradeAgent.Report(review, "伤害提示", "无对照", null);
        var damage = new DamageAnalysis.Result(cause, "命中说明", List.of(), List.of(), List.of(),
                1200L, DamageAnalysis.Origin.MODEL);
        return new Snapshot(UUID.randomUUID(), UUID.randomUUID(), new TradeAgent.Context("16", hero, "剑姬", "线中央"),
                trade, damage);
    }

    @Test void persistsFullEvidenceAndChecksCombinedFiltersAfterRestart() throws Exception {
        String file = dir.resolve("history.sqlite3").toString();
        var replay = UUID.randomUUID();
        var report = sample("诺手", "疑似小兵攻击");
        UUID id;
        try (var sqlite = new SqliteFrameJobStore(file)) {
            var store = new ReportStore(sqlite, new ObjectMapper());
            id = store.save(replay, report);
            store.save(replay, sample("诺手", "未知"));
            store.save(replay, sample("武器", "疑似小兵攻击"));
        }
        try (var sqlite = new SqliteFrameJobStore(file)) {
            var store = new ReportStore(sqlite, new ObjectMapper());
            var saved = store.find(id).orElseThrow();
            assertEquals(report, saved.snapshot());
            assertEquals(replay, saved.summary().replayId());
            long time = saved.summary().createdAt();
            assertEquals(List.of(saved.summary()), store.search(
                    new Filter("诺手", "剑姬", "疑似小兵攻击", time, time + 1), 1, 5).items());
            assertEquals(0, store.search(new Filter("", "", "", null, time), 1, 5).total());
            assertEquals(0, store.search(new Filter("' OR 1=1 --", "", "", null, null), 1, 5).total());
            var all = new Filter("", "", "", null, null);
            assertEquals(3, store.search(all, 1, 1).total());
            assertNotEquals(store.search(all, 1, 1).items(), store.search(all, 2, 1).items());
            assertTrue(store.search(all, 4, 1).items().isEmpty());
            assertTrue(store.find(UUID.randomUUID()).isEmpty());
        }
    }
}
