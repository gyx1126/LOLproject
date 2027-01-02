package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.MatchScanner.*;

class MatchRecoveryTests {
    static void fencing(CatalogDatabase db, MatchRunStore old, MatchRunStore next) {
        var input = new MatchRunStore.Input(UUID.randomUUID(), new TradeAgent.Context("", "甲", "", ""), "");
        var id = old.submit(input, UUID.randomUUID()).runId();
        var lease = old.claim();
        var empty = new Progress(2, 2, 0, 1, List.of(), 1, 1, 0, false);
        old.plan(lease, List.of(new Window(null, null)), empty);
        var p = new Progress(2, 2, 0, 1, List.of(new Segment(100, 900, 100, "未知", "", null)), 1, 1, 0, false);
        db.catalog(true, c -> MysqlQueue.update(c, "UPDATE match_runs SET heartbeat=0 WHERE run_id=?", id));
        assertFalse(old.renew(lease));
        assertThrows(CancellationException.class, () -> old.commit(lease, 0, p, null, null));
        var taken = next.claim();
        assertEquals(id, taken.run());
        assertNotEquals(lease.token(), taken.token());
        assertEquals(1, taken.plan().size());
        assertThrows(CancellationException.class, () -> old.save(lease, "FAILED", null, ""));
        assertThrows(CancellationException.class, () -> old.commit(lease, 0, p, null, null));
        assertThrows(RuntimeException.class, () -> next.commit(taken, 0, p,
                new ReportStore.Snapshot(null, null, input.context(), null, null), UUID.randomUUID()));
        assertEquals(empty, next.find(input.replayId(), id).progress());
        next.commit(taken, 0, p, null, null);
        assertThrows(CancellationException.class, () -> next.commit(taken, 0, p, null, null));
        next.stop(input.replayId(), id);
        assertNull(old.claim());
        assertFalse(next.renew(taken));
        assertThrows(CancellationException.class, () -> next.save(taken, "DONE", p, ""));
        assertEquals("STOPPED", next.find(input.replayId(), id).state());
    }

    @Test void staleAndCancelledWorkersCannotWrite(@TempDir Path dir) throws Exception {
        try (var db = new SqliteFrameJobStore(dir.resolve("db").toString())) {
            fencing(db, new MatchRunStore(db, new ObjectMapper()), new MatchRunStore(db, new ObjectMapper()));
        }
    }
}
