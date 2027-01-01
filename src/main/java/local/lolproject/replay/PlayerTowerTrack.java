package local.lolproject.replay;

import java.util.List;
import java.util.Optional;
import local.lolproject.replay.vision.PlayerField.View;
import local.lolproject.replay.vision.PracticeScene.Spot;

/** A player-view track requires a tower, moving bolt and synchronized loss on both bars. */
final class PlayerTowerTrack {
    private PlayerTowerTrack() {}

    static Optional<DamageAnalysis.Result> find(List<View> views, DamageEvidence evidence) {
        if (views.size() != 9 || evidence.frames().size() != 9) return Optional.empty();
        int drop = -1;
        for (int i = 0; i < views.size(); i++) {
            var frame = evidence.frames().get(i);
            var fill = frame.observation().fill();
            if (fill == null || fill.width() != 470 || views.get(i).scene() == null) return Optional.empty();
            if (i == 0) continue;
            var before = evidence.frames().get(i - 1);
            long step = frame.atMs() - before.atMs();
            if (step < 150 || step > 200) return Optional.empty();
            if (evidence.dropsAt(i)) {
                if (drop >= 0) return Optional.empty();
                drop = i;
            }
        }
        if (drop < 3) return Optional.empty();
        for (int last = Math.max(2, drop - 3); last < drop; last++) {
            var origin = stableTower(views, last - 2, drop);
            if (origin == null || !path(views, origin, last)) continue;
            if (!consistent(views, evidence, last, drop)) {
                return Optional.of(evidence.result("未知", "疑似塔弹，但目标、双血条或其他攻击存在冲突。"));
            }
            long time = evidence.frames().get(drop).atMs();
            return Optional.of(evidence.result("疑似防御塔攻击",
                    "塔身方向的大弹连续三帧接近玩家后消失，随后头顶与底部血条同步下降。回跳至首次确认双血条下降的采样帧，请核实。", time));
        }
        return Optional.empty();
    }

    private static Spot stableTower(List<View> views, int start, int end) {
        Spot first = null;
        int count = 0;
        for (int i = start; i <= end; i++) {
            var origin = views.get(i).lock().origin();
            if (origin == null) continue;
            if (first == null) {
                if (i > start + 1) return null;
                first = origin;
            }
            if (origin.distance(first) > 45) return null;
            count++;
        }
        return count >= 2 ? first : null;
    }

    private static boolean path(List<View> views, Spot origin, int last) {
        double previous = 0, speed = 0;
        for (int i = last - 2; i <= last; i++) {
            Spot shot = null;
            for (var point : views.get(i).scene().bolts()) {
                if (point.distance(origin) < 60) continue; // stationary muzzle glow
                if (shot != null || !origin.aligned(point, 36)) return false;
                shot = point;
            }
            if (shot == null || shot.radius() >= origin.radius()) return false;
            double radius = shot.radius();
            if (i == last - 2 && (radius < 200 || radius < origin.radius() * 0.5)) return false;
            if (i > last - 2) {
                double step = previous - radius;
                if (step < 55 || step > 220 || (speed > 0 && Math.abs(speed - step) > 65)) return false;
                speed = step;
            }
            previous = radius;
        }
        return previous <= 105 && views.get(last + 1).scene().bolts().isEmpty();
    }

    private static boolean consistent(List<View> views, DamageEvidence evidence, int last, int drop) {
        int start = last - 2;
        for (int i = start; i <= drop; i++) {
            var view = views.get(i);
            if (view.lock().crowded() || (i > last && !view.scene().bolts().isEmpty())) return false;
            var bar = view.scene().bar();
            var hud = evidence.frames().get(i).observation().fill();
            if (Math.abs(bar.fill().min() / 80.0 - hud.min() / 470.0) > 0.07) return false;
            if (i == start) continue;
            var prior = views.get(i - 1).scene().bar();
            var previousHud = evidence.frames().get(i - 1).observation().fill();
            if (hud.fellTo(previousHud) || (i == drop && !previousHud.fellTo(hud))) return false;
            if (Math.hypot(prior.x() - bar.x(), prior.y() - bar.y()) > 65
                    || prior.fill().fellTo(bar.fill()) != (i == drop)
                    || bar.fill().fellTo(prior.fill())) return false;
        }
        return true;
    }
}
