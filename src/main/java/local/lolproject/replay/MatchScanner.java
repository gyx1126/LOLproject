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
    record Progress(int sampled, int total, int unreadable, int candidates, List<Segment> segments,
                    int rawDrops, int planned, int extraSamples, boolean adaptive) {
        Progress(int sampled, int total, int unreadable, int candidates, List<Segment> segments) {
            this(sampled, total, unreadable, candidates, segments, candidates, 0, 0, false);
        }
    }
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

    private final HudSampler hud;

    MatchScanner(ReviewTools tools, ReviewWorkflow workflow) {
        this(tools, workflow, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    MatchScanner(ReviewTools tools, ReviewWorkflow workflow, HudSampler hud) {
        this.hud = hud;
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

    static boolean drop(Evidence left, Evidence right) {
        if (left == null || !readable(left) || !readable(right) || right.atMs() - left.atMs() < 400) return false;
        var a = left.observation().fill();
        var b = right.observation().fill();
        if (a != null && b != null && a.width() != b.width()) return false;
        return TradeReview.compare(left, right).hasDrop();
    }

    Progress scan(UUID id, long duration, TradeAgent.Context context, String focus, Consumer<Progress> update)
            throws IOException, InterruptedException {
        MatchCheckpoint checkpoint = update instanceof MatchCheckpoint cp ? cp : null;
        if (checkpoint != null && checkpoint.lease.plan() != null)
            return resume(id, context, focus, update, checkpoint, checkpoint.lease.plan(), checkpoint.lease.progress());
        var coarse = hud == null ? List.<Evidence>of() : hud.coarse(id, duration,
                () -> update.accept(new Progress(0, 0, 0, 0, List.of())));
        boolean adaptive = !coarse.isEmpty();
        var times = adaptive ? coarse.stream().map(Evidence::atMs).toList() : times(duration);
        var windows = new ArrayList<Window>();

        Evidence previous = null;
        int sampled = 0, unknown = 0;
        for (long time : times) {
            var current = adaptive ? coarse.get(sampled) : sample(id, time);
            if (!readable(current)) unknown++;
            if (drop(previous, current)) windows.add(new Window(previous, current));
            previous = current;
            update.accept(new Progress(++sampled, times.size(), unknown, windows.size(), List.of()));
        }
        var events = MatchEvents.merge(windows);
        var selected = MatchEvents.select(events, duration);
        var status = new Progress(sampled, times.size(), unknown, events.size(), List.of(),
                windows.size(), selected.size(), 0, adaptive);
        if (checkpoint != null) checkpoint.store.plan(checkpoint.lease, selected, status);
        return resume(id, context, focus, update, checkpoint, selected, status);
    }

    private Progress resume(UUID id, TradeAgent.Context context, String focus, Consumer<Progress> update,
                            MatchCheckpoint checkpoint, List<Window> selected, Progress status)
            throws IOException, InterruptedException {
        var segments = new ArrayList<>(status.segments());
        int extra = status.extraSamples();
        boolean adaptive = status.adaptive();
        update.accept(status);
        for (int index = segments.size(); index < selected.size(); index++) {
            var window = selected.get(index);
            if (Thread.interrupted()) throw new InterruptedException();
            Optional<Window> target = Optional.of(window);
            if (adaptive && window.after().atMs() - window.before().atMs() > 1600) {
                var snapshot = status;
                var dense = hud.dense(id, window.before().atMs(), window.after().atMs(), () -> update.accept(snapshot));
                extra += dense.size();
                target = MatchEvents.locate(window, dense);
            }
            update.accept(status);
            segments.add(target.isPresent() ? inspect(id, target.get(), context, focus, checkpoint)
                    : new Segment(window.before().atMs(), window.after().atMs(), window.before().atMs(),
                            "未知", "加密采样未能确认连续下降。", null));
            segments.sort(Comparator.comparingLong(Segment::startMs));
            status = new Progress(status.sampled(), status.total(), status.unreadable(), status.candidates(),
                    List.copyOf(segments), status.rawDrops(), selected.size(), extra, adaptive);
            if (checkpoint != null) checkpoint.commit(index, status);
            else update.accept(status);
        }
        return status;
    }

    private Segment inspect(UUID id, Window window, TradeAgent.Context context, String focus, MatchCheckpoint checkpoint)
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
        var result = checkpoint == null ? workflow.window(id, left.atMs(), right.atMs(), context, focus)
                : workflow.window(id, left.atMs(), right.atMs(), context, focus, checkpoint);
        var damage = result.damage();
        return new Segment(left.atMs(), right.atMs(), damage.contactMs() == null ? left.atMs() : damage.contactMs(),
                damage.cause(), damage.detail(), result.reportId());
    }
}
