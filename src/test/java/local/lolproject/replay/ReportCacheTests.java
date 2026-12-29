package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.ReportStore.*;

class ReportCacheTests {
    @Test void shortNegativeLifetimeAndSpreadPositiveExpiration() {
        Set<Integer> values = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            int empty = ReportCache.ttl(new Page(0, List.of()));
            assertTrue(empty >= 10 && empty <= 20);
            assertTrue(ReportCache.ttl(null) <= 20);
            values.add(ReportCache.ttl("found"));
        }
        assertTrue(values.size() > 1 && values.stream().allMatch(t -> t >= 120 && t <= 180));
    }

    @Test void sqliteDoesNotContactRedisEvenIfEnabled(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var json = new ObjectMapper();
        try (var db = new SqliteFrameJobStore(dir.resolve("reports.sqlite3").toString());
             var reader = new ReportReader(new ReportStore(db, json), db, json, true, 1, "")) {
            assertNull(reader.cache);
            assertTrue(reader.find(UUID.randomUUID()).isEmpty());
        }
    }
}
