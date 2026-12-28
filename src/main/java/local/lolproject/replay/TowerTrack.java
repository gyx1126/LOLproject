package local.lolproject.replay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import local.lolproject.replay.vision.TowerScene;
import local.lolproject.replay.vision.TowerScene.Point;

final class TowerTrack {
    @FunctionalInterface
    interface Sampler { TowerScene read(long atMs) throws IOException; }

    record Hit(long contactMs, int dropIndex) {}

    static Optional<Hit> find(List<TowerScene> scenes, DamageEvidence evidence, Sampler sampler) throws IOException {
        int first = -1, last = -1, drop = -1;
        for (int i = 0; i < scenes.size(); i++) {
            var scene = scenes.get(i);
            if (scene.ambiguous()) return Optional.empty();
            if (evidence.dropsAt(i)) {
                if (drop >= 0) return Optional.empty();
                drop = i;
            }
            if (scene.shot() == null) continue;
            if (first < 0) first = i;
            else if (last != i - 1) return Optional.empty();
            last = i;
        }
        if (first < 0 || last <= first || last + 1 >= scenes.size() || drop < last) return Optional.empty();
        var launch = scenes.get(first);
        for (int i = first; i <= drop; i++) {
            var target = scenes.get(i).target();
            if (target == null || i > first && target.distance(scenes.get(i - 1).target()) > 90) {
                return Optional.empty();
            }
        }
        var secondTower = scenes.get(first + 1).tower();
        if (launch.tower() == null || secondTower == null || launch.tower().distance(secondTower) > 90
                || !onPath(launch.tower(), launch, 40)) {
            return Optional.empty();
        }
        var path = new ArrayList<>(scenes.subList(first, last + 1));
        var frames = evidence.frames();
        long contact = frames.get(last).atMs();
        // Refine the approach or the gap before disappearance, at most once.
        boolean near = distance(path.getLast()) <= 55;
        if (!near || path.size() == 2) {
            int left = near ? last - 1 : last;
            long mid = (frames.get(left).atMs() + frames.get(left + 1).atMs()) / 2;
            var extra = sampler.read(mid);
            if (extra.ambiguous() || extra.shot() == null || extra.target() == null) return Optional.empty();
            path.add(left - first + 1, extra);
            if (!near) contact = mid;
        }
        long lag = frames.get(drop).atMs() - contact;
        if (lag < 0 || lag > 800 || distance(path.getLast()) > 55 || distance(launch) < 150) {
            return Optional.empty();
        }
        for (int i = 1; i < path.size(); i++) {
            var previous = path.get(i - 1);
            var current = path.get(i);
            if (previous.target().distance(current.target()) > 90 || distance(previous) - distance(current) < 15
                    || !onPath(launch.shot(), current, launch.target(), 45)) return Optional.empty();
        }
        return Optional.of(new Hit(contact, drop));
    }

    private static double distance(TowerScene scene) {
        return scene.target().distance(scene.shot());
    }

    private static boolean onPath(Point origin, TowerScene scene, int tolerance) {
        return distance(scene) < origin.distance(scene.target()) && onPath(origin, scene, scene.target(), tolerance);
    }

    // Compare in target-relative coordinates so camera pans don't look like projectile movement.
    private static boolean onPath(Point origin, TowerScene scene, Point reference, int tolerance) {
        double dx = origin.x() - reference.x(), dy = origin.y() - reference.y();
        double x = scene.shot().x() - scene.target().x(), y = scene.shot().y() - scene.target().y();
        return dx * x + dy * y >= 0 && Math.abs(dx * y - dy * x) <= tolerance * Math.hypot(dx, dy);
    }
}
