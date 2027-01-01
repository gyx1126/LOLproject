package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static local.lolproject.replay.KnowledgeIndex.Card;

/** Markdown is data only. Never fetch links or follow local symbolic links. */
final class KnowledgeDocuments {
    record FileData(String text, List<Card> cards) {}
    record Dataset(Map<Path, FileData> files, List<Card> cards) {}
    private final List<Card> bundled;
    private final Path directory;

    KnowledgeDocuments(ObjectMapper mapper, Path directory) throws IOException {
        this.directory = directory;
        try (var json = getClass().getResourceAsStream("/knowledge.json");
             var md = getClass().getResourceAsStream("/top-lane.md")) {
            var base = new ArrayList<>(List.of(mapper.readValue(json, Card[].class)));
            base.addAll(parse(new String(md.readAllBytes(), StandardCharsets.UTF_8)));
            bundled = List.copyOf(base);
        }
    }

    Dataset base() { return new Dataset(Map.of(), bundled); }

    Dataset read(Dataset last) throws IOException {
        if (directory == null || Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return base();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw invalid();
        var docs = new LinkedHashMap<Path, FileData>();
        var cards = new LinkedHashSet<>(bundled);
        try (var stream = Files.list(directory)) {
            var paths = stream.filter(p -> p.toString().endsWith(".md")).limit(33).sorted().toList();
            if (paths.size() > 32) throw invalid();
            for (var path : paths) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 65536)
                    throw invalid();
                var text = Files.readString(path);
                var entry = last.files().get(path);
                if (entry == null || !entry.text().equals(text)) entry = new FileData(text, parse(text));
                docs.put(path, entry);
                cards.addAll(entry.cards());
                if (cards.size() > 256) throw invalid();
            }
        }
        return new Dataset(Map.copyOf(docs), List.copyOf(cards));
    }

    static List<Card> parse(String text) throws IOException {
        var result = new ArrayList<Card>();
        String[] meta = null;
        String section = null;
        boolean needsCard = false;
        for (String part : text.replace("\uFEFF", "").replace("\r\n", "\n").strip().split("\\n[ \\t]*\\n+")) {
            String block = part.strip();
            if (block.startsWith("# ")) {
                if (needsCard || block.contains("\n")) throw invalid();
                meta = block.substring(2).split("\\s*\\|\\s*", -1);
                if (meta.length != 3 || meta[0].isBlank() || meta[0].length() > 32
                        || meta[1].isBlank() || meta[1].length() > 100 || meta[2].length() > 512) throw invalid();
                try {
                    URI url = URI.create(meta[2]);
                    if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null)
                        throw invalid();
                } catch (IllegalArgumentException badUrl) { throw invalid(); }
                section = null;
                needsCard = true;
            } else if (block.startsWith("## ")) {
                if (meta == null || (section != null && needsCard)) throw invalid();
                section = block.substring(3);
                var allowed = meta[0].equals("兵线") ? Set.of("小兵", "己方塔前", "敌方塔前", "线中央")
                        : Set.of("技能", "强势期");
                if (!allowed.contains(section)) throw invalid();
                needsCard = true;
            } else {
                var lines = block.lines().toList();
                if (section == null || lines.size() != 2 || !lines.get(1).startsWith("> ")
                        || lines.get(1).substring(2).isBlank() || block.length() > 200) throw invalid();
                boolean wave = meta[0].equals("兵线");
                result.add(new Card(wave ? "兵线" : section, wave ? "" : meta[0], lines.get(0),
                        lines.get(1).substring(2), meta[1], meta[2], wave ? section : null));
                needsCard = false;
            }
        }
        if (needsCard || result.isEmpty()) throw invalid();
        return List.copyOf(result);
    }

    private static IOException invalid() {
        return new IOException("检查 Markdown 标题、来源、段落和导入上限。");
    }
}
