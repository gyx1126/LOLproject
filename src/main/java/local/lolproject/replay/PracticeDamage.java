package local.lolproject.replay;

import java.util.List;
import local.lolproject.replay.vision.PracticeScene;
import local.lolproject.replay.vision.PracticeScene.Spot;

/** Only the cropped training HUD uses this branch. Times and points are from the video. */
final class PracticeDamage {
    static DamageAnalysis.Result classify(List<PracticeScene> scenes, DamageEvidence evidence) {
        if (scenes.size() != 9 || scenes.stream().anyMatch(java.util.Objects::isNull)) {
            return evidence.result("未知", "头顶血条不清或采样过疏，请选择不超过 1.6 秒的受击片段。");
        }
        for (int i = 1; i < scenes.size(); i++) {
            var a = scenes.get(i - 1).bar();
            var b = scenes.get(i).bar();
            if (Math.hypot(a.x() - b.x(), a.y() - b.y()) > 100 || b.fill().min() - a.fill().max() > 4) {
                return evidence.result("未知", "目标位置或血条不连续。");
            }
        }
        int drop = -1;
        for (int i = 1; i < scenes.size(); i++) {
            if (evidence.dropsAt(i)) {
                if (drop >= 0) return evidence.result("未知", "存在多次下降，无法排除混合伤害。");
                drop = i;
            }
        }
        if (drop < 0) return evidence.result("未知", "相邻帧未确认血条下降。");
        if (scenes.stream().anyMatch(s -> !s.towers().isEmpty())) {
            int contact = towerHit(scenes, drop);
            if (contact >= 0) return evidence.result("疑似防御塔攻击",
                    "塔身方向的大弹连续靠近黄条英雄，在身边消失后血量下降。请回看核对。",
                    evidence.frames().get(contact).atMs());
        } else if (scenes.stream().noneMatch(s -> s.enemy() || !s.bolts().isEmpty())) {
            int contact = minionHit(scenes, drop);
            if (contact >= 0) return evidence.result("疑似小兵攻击",
                    "小兵方向的细弹靠近黄条英雄，随后血量下降。请回看核对。",
                    evidence.frames().get(contact).atMs());
        }
        return evidence.result("未知", "未确认单一弹道与黄条英雄的命中关系。");
    }

    private static int towerHit(List<PracticeScene> scenes, int drop) {
        for (int i = Math.max(2, drop - 4); i < drop; i++) {
            var launch = scenes.get(i - 2);
            var approach = scenes.get(i - 1);
            var impact = scenes.get(i);
            if (approach.towers().isEmpty() || impact.towers().isEmpty()) continue;
            if (impact.bolts().stream().filter(b -> b.radius() <= 85).count() != 1) continue;
            if (scenes.get(i + 1).bolts().stream().anyMatch(b -> b.radius() < 120)) continue;
            for (Spot origin : launch.towers()) {
                for (Spot a : launch.bolts()) {
                    if (a.radius() < 150 || a.radius() >= origin.radius() || !origin.aligned(a, 65)) continue;
                    if (approach.towers().stream().noneMatch(t -> t.distance(origin) < 100)) continue;
                    for (Spot b : approach.bolts()) {
                        if (!a.aligned(b, 55) || a.radius() - b.radius() < 30) continue;
                        for (Spot c : impact.bolts()) {
                            if (c.radius() <= 85 && b.radius() - c.radius() >= 25 && a.aligned(c, 50)) return i;
                        }
                    }
                }
            }
        }
        return -1;
    }

    private static int minionHit(List<PracticeScene> scenes, int drop) {
        for (int i = Math.max(1, drop - 3); i <= drop; i++) {
            var start = scenes.get(i - 1);
            var end = scenes.get(i);
            if (start.minions().size() < 2 || end.minions().size() < 2) continue;
            for (Spot unit : start.minions()) {
                for (Spot a : start.darts()) {
                    if (unit.radius() < 90 || unit.distance(a) > 120 || !unit.aligned(a, 30)
                            || a.radius() > unit.radius() || a.radius() < 70) continue;
                    for (Spot b : end.darts()) {
                        if (b.radius() < 65 && a.aligned(b, 22) && a.radius() - b.radius() > 30) return i;
                    }
                }
            }
        }
        return -1;
    }
}
