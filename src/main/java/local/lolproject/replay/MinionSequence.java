package local.lolproject.replay;

import java.util.List;
import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.PracticeScene;

/** Nine samples at 150–200 ms intervals. A match identifies a likely contributor only. */
final class MinionSequence {
    private MinionSequence() {}

    static boolean repeated(DamageEvidence evidence) {
        var fills = evidence.frames().stream().map(f -> f.observation().fill()).toList();
        if (fills.size() != 9 || fills.stream().anyMatch(f -> f == null || f.width() != 470)) return false;
        // Split into two non-overlapping net losses. Never add up isolated negative jitter.
        HealthFill start = fills.getFirst(), end = fills.getLast();
        for (int i = 1; i < fills.size(); i++) {
            if (fills.get(i).min() - fills.get(i - 1).max() > 3) return false;
        }
        for (var middle : fills) {
            if (start.fellTo(middle) && middle.fellTo(end)) return true;
        }
        return false;
    }

    static DamageAnalysis.Result classify(List<PracticeScene> scenes, DamageEvidence evidence) {
        return classify(scenes, evidence, -1);
    }

    static DamageAnalysis.Result classify(List<PracticeScene> scenes, DamageEvidence evidence,
                                          int onlyEnd) {
        if (!eligible(scenes, evidence)) {
            return evidence.result("未知", "目标、血条或伤害来源不清，无法排除其他攻击。");
        }
        var frames = evidence.frames();
        for (int i = 2; i < scenes.size() - 1; i++) {
            if (onlyEnd >= 0 && i != onlyEnd) continue;
            if (!approaches(scenes.get(i - 2), scenes.get(i - 1), scenes.get(i))) continue;
            int hit = lossAfter(evidence, i);
            if (hit >= 0) {
                return evidence.result("疑似小兵攻击", "连续掉血期间，小兵方向的细弹连续三帧靠近英雄，随后血量下降。"
                        + "仅提示小兵可能参与，不能确定每次伤害来源。", frames.get(hit).atMs());
            }
        }
        return evidence.result("未知", "连续掉血，但小兵弹道与掉血时间无法对应。");
    }

    static boolean eligible(List<PracticeScene> scenes, DamageEvidence evidence) {
        if (scenes.size() != 9 || !repeated(evidence) || scenes.stream().anyMatch(s -> s == null
                || s.enemy() || !s.towers().isEmpty() || !s.bolts().isEmpty())) {
            return false;
        }
        for (int i = 1; i < scenes.size(); i++) {
            var a = scenes.get(i - 1).bar();
            var b = scenes.get(i).bar();
            if (Math.hypot(a.x() - b.x(), a.y() - b.y()) > 65 || b.fill().min() - a.fill().max() > 4) {
                return false;
            }
        }
        return true;
    }

    static int lossAfter(DamageEvidence evidence, int i) {
        var frames = evidence.frames();
        var near = frames.get(i).observation().fill();
        for (int j = i + 1; j <= Math.min(i + 2, frames.size() - 1); j++) {
            if (near.fellTo(frames.get(j).observation().fill())) return j;
        }
        return -1;
    }

    private static boolean approaches(PracticeScene start, PracticeScene middle, PracticeScene end) {
        if (start.minions().size() < 2 || middle.minions().size() < 2 || end.minions().size() < 2) return false;
        for (var a : start.darts()) {
            if (a.radius() < 120 || start.minions().stream().noneMatch(unit ->
                    unit.radius() > a.radius() && unit.distance(a) <= 95 && unit.aligned(a, 40)
                    && middle.minions().stream().anyMatch(next -> unit.distance(next) < 35))) continue;
            for (var b : middle.darts()) {
                double step = a.radius() - b.radius();
                if (step < 25 || step > 85 || !a.aligned(b, 20)) continue;
                for (var c : end.darts()) {
                    double next = b.radius() - c.radius();
                    if (c.radius() <= 80 && next >= 25 && Math.abs(step - next) < 25
                            && a.aligned(c, 20) && b.aligned(c, 20)) return true;
                }
            }
        }
        return false;
    }
}
