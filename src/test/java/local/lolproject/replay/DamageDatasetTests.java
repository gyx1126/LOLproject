package local.lolproject.replay;

import java.util.List;
import org.junit.jupiter.api.Test;

import static local.lolproject.replay.DamageDataset.*;
import static org.junit.jupiter.api.Assertions.*;

class DamageDatasetTests {
    private static final String HEADER = "video,startMs,endMs,hitMs,label,evidence";

    @Test
    void countsFiveClassesAndExcludesUnconfirmedLabels() {
        var results = measure(List.of(
                row(Label.AUTO, "疑似英雄攻击或技能"),
                row(Label.SKILL, "未知"),
                row(Label.MINION, "疑似小兵攻击"),
                row(Label.TURRET, "疑似防御塔攻击"),
                row(Label.MIXED, "疑似防御塔攻击"),
                row(Label.UNKNOWN, "疑似小兵攻击"),
                row(Label.UNKNOWN, "未知")));
        assertEquals(new Metrics(2, 1, 2, 2), results);
        assertEquals("可评分 5，排除 2，准确率 40.0%，误判率 20.0%，未知率 40.0%", results.summary());
        assertEquals(Verdict.WRONG, score(Label.MINION, "疑似英雄攻击或技能"));
        assertEquals(Verdict.UNKNOWN, score(Label.MIXED, "未知"));
    }

    @Test
    void controlsAreExcludedFromDamageAccuracy() {
        assertEquals(Label.NONE, parse(List.of(HEADER, "P10,100,700,400,NONE,未受击")).getFirst().label());
        assertEquals(Verdict.UNSCORED, score(Label.NONE, "疑似防御塔攻击"));
        assertThrows(IllegalArgumentException.class, () -> parse(List.of(HEADER, "P0,100,700,400,NONE,错误编号")));
    }

    @Test
    void falseAlarmsDoNotMixWithAmbiguousSourcesOrKnownDamage() {
        var predictions = List.of(row(Label.NONE, "疑似小兵攻击"), row(Label.NONE, "未知"),
                row(Label.UNKNOWN, "疑似防御塔攻击"), row(Label.MINION, "疑似小兵攻击"));
        assertEquals(new Controls(2, 1, 1, 1), controls(predictions));
        assertEquals(new Metrics(1, 0, 0, 3), measure(predictions));
        assertEquals(new Controls(0, 0, 0, 0), controls(List.of()));
    }

    @Test
    void noReferenceDoesNotMeanPerfectOrZeroAccuracy() {
        assertTrue(measure(List.of(row(Label.UNKNOWN, "未知"))).summary().contains("准确率 N/A"));
    }

    @Test
    void validatesLabelsAndWindowsBeforeDecoding() {
        String valid = "A,100,500,300,AUTO,可见弹道";
        assertEquals(Label.AUTO, parse(List.of(HEADER, valid)).getFirst().label());
        assertThrows(IllegalArgumentException.class, () -> parse(List.of(HEADER, valid, valid)));
        for (var invalid : List.of("A,100,500,800,SKILL,命中", "A,100,400,200,AUTO,过短",
                "B,0,10001,200,MINION,过长", "A,0,500,200,OTHER,拼写", "A,0,500,200,UNKNOWN,")) {
            assertThrows(IllegalArgumentException.class, () -> parse(List.of(HEADER, invalid)));
        }
    }

    private Prediction row(Label label, String cause) {
        return new Prediction(new Sample("A", 0, 500, 250, label, "合成测试"), cause, "", false);
    }
}
