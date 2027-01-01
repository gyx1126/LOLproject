package local.lolproject.replay;

import java.util.*;
import local.lolproject.replay.MatchScanner.Window;
import local.lolproject.replay.TradeReview.Evidence;

final class MatchEvents {
    record Event(Window peak, long start, long end, double loss) {}

    static List<Event> merge(List<Window> windows) {
        var events = new ArrayList<Event>();
        for (var w : windows) {
            var prev = events.isEmpty() ? null : events.getLast();
            long start = w.before().atMs(), end = w.after().atMs();
            if (prev != null && prev.end == start && end - prev.start <= 12000) {
                var peak = prev.peak.loss() >= w.loss() ? prev.peak : w;
                events.set(events.size() - 1, new Event(peak, prev.start, end, prev.loss + w.loss()));
            } else events.add(new Event(w, start, end, w.loss()));
        }
        return events;
    }

    static List<Window> select(List<Event> events, long duration) {
        int budget = (int) Math.min(12, 4 + duration / 240000);
        var ranked = events.stream().sorted(Comparator.comparingDouble(Event::loss).reversed()).toList();
        var selected = new LinkedHashSet<Window>();
        var seen = new HashSet<Long>();
        for (var event : ranked) {
            if (seen.add(event.start * budget / duration)) selected.add(event.peak);
        }
        for (var event : ranked) {
            if (selected.size() >= budget) break;
            selected.add(event.peak);
        }
        return List.copyOf(selected);
    }

    static Optional<Window> locate(Window coarse, List<Evidence> dense) {
        var frames = new ArrayList<Evidence>();
        frames.add(coarse.before());
        for (var f : dense)
            if (f.atMs() > coarse.before().atMs() && f.atMs() < coarse.after().atMs()) frames.add(f);
        frames.add(coarse.after());
        Window best = null;
        for (int i = 0; i < frames.size(); i++) {
            var left = frames.get(i);
            for (int j = i + 1; j < frames.size(); j++) {
                var right = frames.get(j);
                long span = right.atMs() - left.atMs();
                if (span > 1600 || right.observation().fill() == null
                        || right.atMs() - frames.get(j - 1).atMs() > 600) break;
                if (span < 1200 || !MatchScanner.drop(left, right)) continue;
                var candidate = new Window(left, right);
                if (best == null || candidate.loss() > best.loss()) best = candidate;
            }
        }
        return Optional.ofNullable(best);
    }
}
