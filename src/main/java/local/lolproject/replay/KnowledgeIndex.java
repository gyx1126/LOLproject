package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Small immutable local corpus. Vector failures never disable replay analysis. */
@Component
final class KnowledgeIndex {
    record Card(String category, String hero, String fact, String check, String source, String url, String condition) {
        String text() { return hero + category + fact + check; }
    }
    record Match(Card card, double score) {}
    record Hits(String mode, List<Card> cards) {}
    private final List<Card> cards;
    private final Supplier<EmbeddingModel> factory;
    private EmbeddingModel model;
    private List<float[]> vectors;
    private boolean offline;

    @Autowired
    KnowledgeIndex(ObjectMapper mapper) throws IOException {
        this(mapper, () -> new BgeSmallZhV15QuantizedEmbeddingModel(Runnable::run));
    }

    KnowledgeIndex(ObjectMapper mapper, Supplier<EmbeddingModel> factory) throws IOException {
        this.factory = factory;
        try (var in = KnowledgeIndex.class.getResourceAsStream("/knowledge.json")) {
            cards = List.of(mapper.readValue(in, Card[].class));
        }
    }

    private float[] embed(String text) {
        return model.embed(text).content().vector();
    }

    private float[] vector(String query) {
        if (offline) return null;
        try {
            if (model == null) {
                model = factory.get();
                vectors = cards.stream().map(c -> embed(c.text())).toList();
            }
            return embed("为这个句子生成表示以用于检索相关文章：" + query);
        } catch (RuntimeException | LinkageError unavailable) {
            offline = true;
            org.slf4j.LoggerFactory.getLogger(KnowledgeIndex.class)
                    .warn("Using keyword retrieval: {}", unavailable.getClass().getSimpleName());
            return null;
        }
    }

    synchronized Hits search(String query, Set<String> heroes, boolean waves) {
        var q = vector(query);
        var words = pairs(query);
        var ranked = new ArrayList<Match>();
        for (int i = 0; i < cards.size(); i++) {
            var card = cards.get(i);
            if (card.hero().isEmpty() ? !waves : !heroes.contains(card.hero())) continue;
            var tokens = pairs(card.text());
            int total = words.size() + tokens.size();
            tokens.retainAll(words);
            double lexical = 2.0 * tokens.size() / Math.max(total, 1);
            double score = q == null ? lexical : 0.65 * cosine(q, vectors.get(i)) + 0.35 * lexical;
            ranked.add(new Match(card, score));
        }
        ranked.sort(Comparator.comparingDouble(Match::score).reversed());
        return new Hits(q == null ? "KEYWORD" : "HYBRID", ranked.stream().map(Match::card).toList());
    }

    private static Set<String> pairs(String text) {
        var result = new HashSet<String>();
        for (int i = 1; i < text.length(); i++) result.add(text.substring(i - 1, i + 1));
        return result;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0, x = 0, y = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            x += a[i] * a[i];
            y += b[i] * b[i];
        }
        return x * y == 0 ? 0 : dot / Math.sqrt(x * y);
    }
}
