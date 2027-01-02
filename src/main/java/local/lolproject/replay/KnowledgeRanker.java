package local.lolproject.replay;

import java.util.*;
import static local.lolproject.replay.KnowledgeIndex.Card;

final class KnowledgeRanker {
    enum Mode { LEGACY, BM25, VECTOR, MIXED, ALIAS, RERANK }
    private static final Map<String,String> ALIASES = Map.ofEntries(
            Map.entry("剑姬", "菲奥娜"), Map.entry("武器大师", "贾克斯"), Map.entry("武器", "贾克斯"),
            Map.entry("狗熊", "沃利贝尔"), Map.entry("鳄鱼", "雷克顿"), Map.entry("腕豪", "瑟提"),
            Map.entry("青钢影", "卡蜜尔"), Map.entry("石头人", "墨菲特"), Map.entry("狗头", "内瑟斯"),
            Map.entry("诺手", "德莱厄斯"));
    static String canonical(String hero) { return ALIASES.getOrDefault(hero, hero); }

    static String normalize(String query) {
        query = query.replace("武器大师", "贾克斯");
        for (var alias : ALIASES.entrySet()) query = query.replace(alias.getKey(), alias.getValue());
        return query;
    }

    private final Map<Card, Map<String, Integer>> terms = new HashMap<>();
    private final Map<String, Integer> frequency = new HashMap<>();
    private final Map<Card, Integer> sizes = new HashMap<>();
    private final double average;

    KnowledgeRanker(List<Card> cards) {
        for (var card : cards) {
            var words = tokenize(card.text());
            terms.put(card, words);
            words.keySet().forEach(w -> frequency.merge(w, 1, Integer::sum));
            sizes.put(card, words.values().stream().mapToInt(Integer::intValue).sum());
        }
        average = sizes.values().stream().mapToInt(i -> i).average().orElse(1);
    }

    private static Map<String, Integer> tokenize(String text) {
        var result = new HashMap<String, Integer>();
        for (var word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            for (int i = 0; i < word.length(); i++) {
                result.merge(word.substring(i, i + 1), 1, Integer::sum);
                if (i > 0) result.merge(word.substring(i - 1, i + 1), 1, Integer::sum);
            }
        }
        return result;
    }

    private double bm25(Card card, Set<String> words) {
        double norm = 1.2 * (0.25 + 0.75 * sizes.get(card) / average);
        double sum = 0;
        for (var w : words) {
            int tf = terms.get(card).getOrDefault(w, 0);
            if (tf == 0) continue;
            int df = frequency.get(w);
            double idf = Math.log1p((terms.size() - df + 0.5) / (df + 0.5));
            sum += (w.length() == 1 ? 0.35 : 1) * idf * 2.2 * tf / (tf + norm);
        }
        return sum;
    }

    private static Set<String> pairs(String text) {
        var result = new HashSet<String>();
        for (int i = 1; i < text.length(); i++) result.add(text.substring(i - 1, i + 1));
        return result;
    }

    private static double legacy(String text, Set<String> query, double cosine) {
        var tokens = pairs(text);
        int total = query.size() + tokens.size();
        tokens.retainAll(query);
        return 0.65 * cosine + 0.35 * 2 * tokens.size() / Math.max(total, 1);
    }

    List<Card> rank(String query, List<Card> pool, Map<Card, Double> semantic, Mode mode) {
        if (mode == Mode.ALIAS || mode == Mode.RERANK) {
            query = normalize(query);
        }
        var words = tokenize(query).keySet();
        var pairs = pairs(query);
        var scores = new LinkedHashMap<Card, Double>();
        double max = 0;
        for (var card : pool) {
            double cos = semantic.getOrDefault(card, 0.0);
            double value = switch (mode) {
                case LEGACY -> legacy(card.text(), pairs, cos);
                case VECTOR -> cos;
                default -> bm25(card, words);
            };
            max = Math.max(max, value);
            scores.put(card, value);
        }
        if (mode == Mode.MIXED || mode == Mode.ALIAS || mode == Mode.RERANK) {
            double scale = max > 0 ? max : 1;
            scores.replaceAll((c, lexical) -> 0.65 * semantic.get(c) + 0.35 * lexical / scale);
        }
        var order = Comparator.<Card>comparingDouble(scores::get).reversed();
        var ranked = new ArrayList<>(pool);
        ranked.sort(order);
        if (mode == Mode.RERANK) {
            var top = ranked.subList(0, Math.min(8, ranked.size()));
            for (var c : top) {
                double bonus = !c.hero().isEmpty() && query.contains(c.hero()) ? 0.4 : 0;
                long overlap = pairs.stream().filter(c.fact()::contains).count();
                scores.put(c, scores.get(c) + bonus + 0.15 * overlap / Math.max(1, pairs.size()));
            }
            top.sort(order);
        }
        return ranked;
    }
}
