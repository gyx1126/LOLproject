package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.io.IOException;
import java.nio.file.*;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeDocumentsTests {
    @TempDir Path directory;
    private final String doc = """
            # 测试英雄 | 本地样例 | https://example.org/test

            ## 技能

            第一段。
            > 检查第一段。

            第二段。
            > 检查第二段。
            """;

    @Test void reusesUnchangedVectorsAndRollsBackInvalidBatch() throws Exception {
        var model = mock(EmbeddingModel.class);
        when(model.embed(anyString())).thenReturn(Response.from(Embedding.from(new float[]{1, 0})));
        var index = new KnowledgeIndex(new ObjectMapper(), () -> model, directory);
        var heroes = Set.of("测试英雄");
        var file = directory.resolve("test.md");
        Files.writeString(file, doc.replace("\n", "\r\n"));
        assertEquals(2, index.reload().added());
        var cards = index.search("问题", heroes, false).cards();
        assertEquals(2, cards.size());
        assertEquals("本地样例", cards.getFirst().source());
        assertEquals(new KnowledgeIndex.Update(1, 29, 0, 0, 29), index.reload());
        clearInvocations(model);
        Files.writeString(file, doc.replace("第一段", "新段"));
        assertEquals(new KnowledgeIndex.Update(1, 29, 1, 1, 28), index.reload());
        index.search("问题", heroes, false);
        verify(model, times(2)).embed(anyString()); // one changed chunk and the query
        Files.writeString(file, doc);
        var bad = Files.writeString(directory.resolve("invalid.md"), "未标注的文本");
        assertThrows(IOException.class, index::reload);
        assertTrue(index.search("问题", heroes, false).cards().stream().anyMatch(c -> c.fact().startsWith("新")));
        Files.delete(bad);
        Files.delete(file);
        assertEquals(new KnowledgeIndex.Update(0, 27, 0, 2, 27), index.reload());
        assertTrue(index.search("问题", heroes, false).cards().isEmpty());
    }

    @Test void rejectsMissingCitationsAndOversizedChunks() {
        assertThrows(IOException.class, () -> KnowledgeDocuments.parse(doc.replace("https:", "file:")));
        assertThrows(IOException.class, () -> KnowledgeDocuments.parse(doc.replace("第一段", "很长".repeat(200))));
        assertThrows(IOException.class, () -> KnowledgeDocuments.parse(doc + "\n## 强势期"));
        assertThrows(IOException.class, () -> KnowledgeDocuments.parse(doc.replace("> ", "")));
    }

    @Test void wavesInheritConditionsAndAliasesStayScoped() throws Exception {
        var wave = KnowledgeDocuments.parse(doc.replace("测试英雄", "兵线").replace("## 技能", "## 线中央"));
        assertEquals("线中央", wave.getFirst().condition());
        assertEquals("", wave.getFirst().hero());
        assertEquals("菲奥娜", KnowledgeRanker.canonical("剑姬"));
        assertEquals("未知英雄", KnowledgeRanker.canonical("未知英雄"));
    }
}
