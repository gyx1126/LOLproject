package local.lolproject.replay;

import org.junit.jupiter.api.Test;
import static local.lolproject.replay.DamageDataset.*;
import static org.junit.jupiter.api.Assertions.*;

class SourceMetricsTests {
    private Prediction row(String id, Label label, String cause) {
        return new Prediction(new Sample(id, 0, 900, 700, label, "test"), cause, "", false);
    }

    @Test void deduplicatesAcrossAliasesAndWeightsClassesEqually() {
        var stats = new SourceMetrics();
        stats.add("a", row("P1", Label.NONE, "未知"));
        stats.add("a", row("P4", Label.NONE, "未知"));
        assertTrue(stats.summary().macroRecall().isEmpty());
        stats.add("b", row("P2", Label.TURRET, "疑似防御塔攻击"));
        stats.add("c", row("P3", Label.TURRET, "未知"));
        stats.add("d", row("P4", Label.MINION, "疑似防御塔攻击"));
        stats.add("e", row("P5", Label.UNKNOWN, "未知"));
        assertEquals(new Metrics(1, 1, 1, 2), stats.summary().metrics());
        assertEquals(0.25, stats.summary().macroRecall().orElseThrow());
        assertEquals(new Controls(1, 0, 1, 0), stats.summary().controls());
        assertThrows(IllegalArgumentException.class, () -> stats.add("b", row("P6", Label.TURRET, "未知")));
        assertThrows(IllegalArgumentException.class, () -> stats.add("a", row("P1", Label.MINION, "未知")));
    }
}
