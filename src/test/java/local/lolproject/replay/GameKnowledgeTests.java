package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GameKnowledgeTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final TradeAgent.Context context = new TradeAgent.Context("26.12", "沃利贝尔", "德莱厄斯", "线中央");
    private final TradeAgent.Example example = new TradeAgent.Example(context, "本地标注", "00:15", "向己方塔拉开");
    private final DamageAnalysis.Result damage = new DamageAnalysis.Result("疑似小兵攻击", "",
            List.of(100L, 500L), List.of(), List.of(), 500L);

    @Test void hybridRetrievalIsScopedAndCited() throws Exception {
        var index = new KnowledgeIndex(mapper);
        var result = new GameKnowledge(index).advise(context, damage, example);
        assertEquals("HYBRID", result.mode());
        assertEquals(Set.of("技能", "强势期", "兵线", "高手案例"),
                Set.copyOf(result.cards().stream().map(KnowledgeIndex.Card::category).toList()));
        for (var card : result.cards()) {
            assertTrue(List.of("", "沃利贝尔", "德莱厄斯").contains(card.hero()));
            assertFalse(card.source().isBlank());
            assertFalse(card.url().isBlank());
        }
        assertTrue(index.search("小兵集火转火", Set.of(), true).cards().getFirst().fact().contains("转火"));
        assertTrue(index.search("冻线控线补尾刀", Set.of(), true).cards().getFirst().check().contains("冻线"));
        assertTrue(index.search("回城推线进塔", Set.of(), true).cards().getFirst().check().contains("回城"));
        var old = new TradeAgent.Context("26.11", context.hero(), context.opponent(), context.lane());
        assertFalse(new GameKnowledge(index).advise(old, damage, example).cards().stream()
                .anyMatch(c -> c.category().equals("高手案例")));
    }

    @Test void missingModelFallsBackOnceAndUnknownDoesNotRetrieve() throws Exception {
        var calls = new AtomicInteger();
        var knowledge = new GameKnowledge(new KnowledgeIndex(mapper, () -> {
            calls.incrementAndGet();
            throw new UnsatisfiedLinkError();
        }));
        var unknown = new DamageAnalysis.Result("未知", "", damage.times(), List.of(), List.of(), null);
        assertTrue(knowledge.advise(context, unknown, example).cards().isEmpty());
        assertTrue(knowledge.advise(context, damage.from(DamageAnalysis.Origin.UNAVAILABLE), example).cards().isEmpty());
        assertEquals(0, calls.get());
        var empty = new TradeAgent.Context("", "", "", "");
        assertEquals(1, knowledge.advise(empty, damage, null).cards().size());
        assertEquals("KEYWORD", knowledge.advise(context, damage, example).mode());
        assertEquals(1, calls.get());
    }

    @Test void oldReportsWithoutAdviceStillDeserialize() throws Exception {
        var snapshot = mapper.readValue("{\"trade\":null,\"damage\":null}", ReportStore.Snapshot.class);
        assertNull(snapshot.advice());
    }
}
