package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.DamageDataset.*;

/** Compare paired local runs without publishing paths or window-level predictions. */
class DamageComparisonIT {
    @Test void compare() throws Exception {
        var json = new ObjectMapper();
        var root = Path.of(System.getProperty("damage.runs", "data/source-qa"));
        for (var variant : List.of("before", "after")) {
            var stats = new SourceMetrics();
            long elapsed = 0;
            for (var mode : List.of("playerHud", "controls", "practice", "damage-set")) {
                var dir = Path.of("data", mode.equals("playerHud") ? "player" : mode);
                var labels = parse(Files.readAllLines(dir.resolve("labels.csv")));
                var files = mode.equals("damage-set") ? List.<String>of() : Files.readAllLines(dir.resolve("videos.txt"));
                var report = json.readTree(root.resolve(variant).resolve(mode + ".json").toFile());
                var rows = json.treeToValue(report.required("predictions"), Prediction[].class);
                assertEquals(labels.size(), rows.length);
                long ms = report.required("elapsedMs").asLong();
                assertTrue(ms > 0);
                elapsed += ms;
                for (int i = 0; i < rows.length; i++) {
                    var s = rows[i].sample();
                    assertEquals(labels.get(i), s, "评测输入发生变化");
                    String video = files.isEmpty() ? s.video()
                            : Path.of(files.get(Integer.parseInt(s.video().substring(1)) - 1)).toRealPath().toString();
                    stats.add(video, rows[i]);
                }
                System.out.println(variant + " " + mode + " ms=" + ms);
            }
            var summary = stats.summary();
            assertEquals(0, summary.controls().falseAlarms());
            System.out.println(variant + " totalMs=" + elapsed + " " + summary);
        }
    }
}
