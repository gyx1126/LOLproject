package local.lolproject.replay;

import java.util.*;
import static local.lolproject.replay.DamageDataset.*;

final class SourceMetrics {
    record Key(String video, long start, long end) {}
    record Summary(Metrics metrics, Controls controls, Map<Label, Metrics> classes, OptionalDouble macroRecall) {}

    private final Map<Key, Prediction> unique = new LinkedHashMap<>();

    void add(String video, Prediction prediction) {
        var s = prediction.sample();
        var key = new Key(video, s.startMs(), s.endMs());
        var previous = unique.putIfAbsent(key, prediction);
        if (previous != null && (previous.sample().label() != s.label()
                || previous.sample().hitMs() != s.hitMs() || !previous.cause().equals(prediction.cause()))) {
            throw new IllegalArgumentException("重复窗口的标注或输出不一致");
        }
    }

    Summary summary() {
        var rows = List.copyOf(unique.values());
        var classes = new EnumMap<Label, Metrics>(Label.class);
        for (var label : Label.values()) {
            var metrics = measure(rows.stream().filter(p -> p.sample().label() == label).toList());
            if (metrics.known() > 0) classes.put(label, metrics);
        }
        var macro = classes.values().stream().mapToDouble(m -> (double) m.correct() / m.known()).average();
        return new Summary(measure(rows), controls(rows), classes, macro);
    }
}
