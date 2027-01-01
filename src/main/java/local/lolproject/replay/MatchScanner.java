package local.lolproject.replay;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import static local.lolproject.replay.TradeReview.Evidence;
import static local.lolproject.replay.vision.ReplayVision.Health.UNKNOWN;

@Component
class MatchScanner {
    record Segment(long startMs, long endMs, long jumpMs, String cause, String detail, UUID reportId) {}
    record Progress(int sampled, int total, int unreadable, int candidates, List<Segment> segments) {}
    record Window(Evidence before, Evidence after) {
        double loss() {
            var a = before.observation().fill();
            var b = after.observation().fill();
            if (a != null && b != null && a.width() == b.width())
                return Math.max(0, a.min() - b.max()) / (double) a.width();
            return 0;
        }
    }

    private final ReviewTools tools;
    private final ReviewWorkflow workflow;

    MatchScanner(ReviewTools tools, ReviewWorkflow workflow) {
        this.tools = tools;
        this.workflow = workflow;
    }

    static List<Long> times(long duration) {
        if (duration <= 0) throw new IllegalArgumentException("录像时长无效");
        long last = Math.max(0, duration - 100);
        long stride = duration <= 60000 ? 1600 : Math.max(duration <= 600000 ? 10000 : 30000,
                (long) Math.ceil(last / 120.0));
        var times = new ArrayList<Long>();
        times.add(0L);
        while (last - times.getLast() > stride) times.add(times.getLast() + stride);
        if (last > 0) times.add(last);
        return times;
    }

    private Evidence sample(UUID id, long at) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        return tools.health(id, tools.frame(id, at, 45000));
    }

    private static boolean readable(Evidence frame) {
        var observation = frame.observation();
        return observation.fill() != null || observation.health() != UNKNOWN;
    }

    private static boolean drop(Evidence left, Evidence right) {
        if (left == null || !readable(left) || !readable(right) || right.atMs() - left.atMs() < 400) return false;
        var a = left.observation().fill();
        var b = right.observation().fill();
        if (a != null && b != null && a.width() != b.width()) return false;
        return TradeReview.compare(left, right).hasDrop();
    }

    Progress scan(UUID id, long duration, TradeAgent.Context context, String focus, Consumer<Progress> update)
            throws IOException, InterruptedException {
        var times = times(duration);
        var windows = new ArrayList<Window>();
        var segments = new ArrayList<Segment>();
        Evidence previous = null;
        int sampled = 0, unknown = 0;
        for (long time : times) {
            var current = sample(id, time);
            if (!readable(current)) unknown++;
            if (drop(previous, current)) windows.add(new Window(previous, current));
            previous = current;
            update.accept(new Progress(++sampled, times.size(), unknown, windows.size(), List.of()));
        }
        windows.sort(Comparator.comparingDouble(Window::loss).reversed());
        for (Window window : windows.stream().limit(3).toList()) {
            if (Thread.interrupted()) throw new InterruptedException();
            segments.add(inspect(id, window, context, focus));
            segments.sort(Comparator.comparingLong(Segment::startMs));
            update.accept(new Progress(sampled, times.size(), unknown, windows.size(), List.copyOf(segments)));
        }
        return new Progress(sampled, times.size(), unknown, windows.size(), List.copyOf(segments));
    }

    private Segment inspect(UUID id, Window window, TradeAgent.Context context, String focus)
            throws IOException, InterruptedException {
        var left = window.before();
        var right = window.after();
        // Narrow only through observed decreases. Never bridge an unreadable midpoint.
        while (right.atMs() - left.atMs() > 1600) {
            // Bisect a grid of roughly 1.5 s windows so player-view minion tracking stays available.
            long span = right.atMs() - left.atMs();
            long parts = (span + 1599) / 1600;
            var mid = sample(id, left.atMs() + (span / parts) * (parts / 2));
            boolean early = drop(left, mid);
            boolean late = drop(mid, right);
            if (!early && !late)
                return new Segment(left.atMs(), right.atMs(), left.atMs(), "未知", "中间画面不足以定位连续下降。", null);
            if (early && (!late || new Window(left, mid).loss() >= new Window(mid, right).loss())) right = mid;
            else left = mid;
        }
        var result = workflow.window(id, left.atMs(), right.atMs(), context, focus);
        var damage = result.damage();
        return new Segment(left.atMs(), right.atMs(), damage.contactMs() == null ? left.atMs() : damage.contactMs(),
                damage.cause(), damage.detail(), result.reportId());
    }
}
