package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import java.io.IOException;
import java.util.*;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import static local.lolproject.replay.KnowledgeRanker.Mode;

/** Small reloadable local corpus. Vector failures never disable replay analysis. */
@Component
final class KnowledgeIndex {
    record Card(String category, String hero, String fact, String check, String source, String url, String condition) {
        String text() { return hero + category + fact + check; }
    }
    record Hits(String mode, List<Card> cards) {}
    record Update(int files, int total, int added, int removed, int reusedVectors) {}
    private final KnowledgeDocuments documents;
    private KnowledgeDocuments.Dataset data;
    private KnowledgeRanker ranker;
    private final Supplier<EmbeddingModel> factory;
    private EmbeddingModel model;
    private final Map<String, float[]> vectors = new HashMap<>();
    private boolean offline;

    @Autowired
    KnowledgeIndex(ObjectMapper mapper, @Value("${replay.knowledge-dir:data/knowledge}") String directory) throws IOException {
        this(mapper, () -> new BgeSmallZhV15QuantizedEmbeddingModel(Runnable::run), Path.of(directory));
    }

    KnowledgeIndex(ObjectMapper mapper) throws IOException {
        this(mapper, () -> new BgeSmallZhV15QuantizedEmbeddingModel(Runnable::run));
    }

    KnowledgeIndex(ObjectMapper mapper, Supplier<EmbeddingModel> factory) throws IOException {
        this(mapper, factory, null);
    }

    KnowledgeIndex(ObjectMapper mapper, Supplier<EmbeddingModel> factory, Path directory) throws IOException {
        this.factory = factory;
        documents = new KnowledgeDocuments(mapper, directory);
        data = documents.base();
        ranker = new KnowledgeRanker(data.cards());
        try { reload(); }
        catch (IOException invalid) {
            org.slf4j.LoggerFactory.getLogger(KnowledgeIndex.class).warn("Local knowledge invalid; using bundled cards");
        }
    }

    List<Card> bundled() { return documents.base().cards(); }

    synchronized Update reload() throws IOException {
        var next = documents.read(data);
        var old = new HashSet<>(data.cards());
        int kept = (int) next.cards().stream().filter(old::contains).count();
        if (!data.cards().equals(next.cards())) {
            var replacement = new KnowledgeRanker(next.cards());
            var keys = new HashSet<>(next.cards().stream().map(Card::text).toList());
            vectors.keySet().retainAll(keys);
            ranker = replacement;
        }
        data = next;
        return new Update(next.files().size(), next.cards().size(), next.cards().size() - kept,
                old.size() - kept, vectors.size());
    }

    private float[] embed(String text) {
        return model.embed(text).content().vector();
    }

    private float[] vector(String query) {
        if (offline) return null;
        try {
            if (model == null) model = factory.get();
            for (var card : data.cards()) vectors.computeIfAbsent(card.text(), this::embed);
            return embed("为这个句子生成表示以用于检索相关文章：" + query);
        } catch (RuntimeException | LinkageError unavailable) {
            offline = true;
            org.slf4j.LoggerFactory.getLogger(KnowledgeIndex.class)
                    .warn("Using keyword retrieval: {}", unavailable.getClass().getSimpleName());
            return null;
        }
    }

    Hits search(String query, Set<String> heroes, boolean waves) {
        return search(query, heroes, waves, Mode.RERANK);
    }

    synchronized Hits search(String query, Set<String> heroes, boolean waves, Mode mode) {
        var q = mode == Mode.BM25 ? null : vector(query);
        var candidates = new ArrayList<Card>();
        var similarity = new HashMap<Card, Double>();
        for (var card : data.cards()) {
            if (card.hero().isEmpty() ? !waves : !heroes.contains(card.hero())) continue;
            candidates.add(card);
            if (q != null) similarity.put(card, cosine(q, vectors.get(card.text())));
        }
        return new Hits(q == null ? "KEYWORD" : "HYBRID",
                ranker.rank(query, candidates, similarity, q == null ? Mode.BM25 : mode));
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
