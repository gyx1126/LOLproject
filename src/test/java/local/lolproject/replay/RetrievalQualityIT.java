package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.KnowledgeRanker.Mode;

class RetrievalQualityIT {
    record Label(String query, Set<String> expected) {}
    private static String key(KnowledgeIndex.Card card) {
        return card.hero().isEmpty() ? card.condition() : card.hero() + card.category();
    }

    @Test void compare() throws Exception {
        var labels = Files.readAllLines(Path.of("tests/fixtures/retrieval.tsv")).stream().map(line -> {
            var columns = line.split("\\t");
            return new Label(columns[0], Set.of(columns[1].split(",")));
        }).toList();
        var index = new KnowledgeIndex(new ObjectMapper());
        var heroes = Set.of("德莱厄斯","沃利贝尔","盖伦","雷克顿","菲奥娜","贾克斯","瑟提","慎","墨菲特","内瑟斯","卡蜜尔","提莫");
        var warm = index.search("预热", heroes, true);
        assertEquals("HYBRID", warm.mode());
        var keys = new HashSet<>(warm.cards().stream().map(RetrievalQualityIT::key).toList());
        assertEquals(27, keys.size());
        assertEquals(36, labels.size());
        for (var label : labels) assertTrue(keys.containsAll(label.expected()), label.query());
        var metrics = new EnumMap<Mode, double[]>(Mode.class);
        var timings = new EnumMap<Mode, List<Long>>(Mode.class);
        for (var mode : Mode.values()) {
            metrics.put(mode, new double[3]);
            timings.put(mode, new ArrayList<>());
            index.search("开团前", heroes, true, mode);
        }
        for (int round = 0; round < 3; round++) {
            var order = new ArrayList<>(List.of(Mode.values()));
            Collections.rotate(order, round * 2);
            for (var label : labels) for (var mode : order) {
                long start = System.nanoTime();
                var hits = index.search(label.query(), heroes, true, mode);
                timings.get(mode).add(System.nanoTime() - start);
                if (mode != Mode.BM25) assertEquals("HYBRID", hits.mode());
                if (round > 0) continue;
                var ranking = hits.cards().stream().map(RetrievalQualityIT::key).toList();
                var m = metrics.get(mode);
                int first = Integer.MAX_VALUE;
                for (String expected : label.expected()) {
                    int rank = ranking.indexOf(expected) + 1;
                    assertTrue(rank > 0);
                    first = Math.min(first, rank);
                    if (rank == 1) m[0] += 1.0 / label.expected().size();
                    if (rank <= 3) m[1] += 1.0 / label.expected().size();
                }
                m[2] += 1.0 / first;
                if (first > 1) System.out.println("MISS " + mode + " " + label.query() + " " + ranking.getFirst());
            }
        }
        for (var mode : Mode.values()) {
            var m = metrics.get(mode);
            if (mode == Mode.RERANK) {
                assertTrue(m[1] / labels.size() >= .90);
                assertTrue(m[2] >= metrics.get(Mode.LEGACY)[2]);
            }
            var ns = timings.get(mode);
            Collections.sort(ns);
            int n = labels.size();
            System.out.printf(Locale.ROOT,"QUALITY %s R1=%.4f R3=%.4f MRR=%.4f avgMs=%.3f p95Ms=%.3f%n",
                    mode, m[0]/n, m[1]/n, m[2]/n, ns.stream().mapToLong(i -> i).average().orElseThrow()/1e6,
                    ns.get((int)Math.ceil(ns.size()*.95)-1)/1e6);
        }
    }
}
