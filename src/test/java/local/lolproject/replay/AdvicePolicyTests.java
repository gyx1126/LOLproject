package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static local.lolproject.replay.KnowledgeIndex.Card;

class AdvicePolicyTests {
    private final TradeAgent.Context context = new TradeAgent.Context("26.12","菲奥娜","慎","己方塔前");
    private final DamageAnalysis.Result hit = new DamageAnalysis.Result("疑似防御塔攻击","",
            List.of(100L,500L),List.of(),List.of(),500L);
    private final String fiora = "https://www.leagueoflegends.com/en-us/champions/fiora/";

    @Test void rejectsMisattributionEvenOnAllowedDomains() throws Exception {
        var cards = new KnowledgeDocuments(new ObjectMapper(), null).base().cards();
        var note = new Card("技能","菲奥娜","破绽命中后回复","检查移速","本地复核",fiora,null);
        assertTrue(AdviceSources.accept(note,cards,"26.12"));
        for (String url : List.of(fiora.replace("fiora","shen"),"https://www.leagueoflegends.com.invalid/x",
                "https://wiki.leagueoflegends.com/en-us/Minion","file:///a","https://user@mobalytics.gg/lol/guides/a"))
            assertFalse(AdviceSources.accept(new Card("技能","菲奥娜",note.fact(),note.check(),note.source(),url,null),
                    cards,"26.12"));
        assertFalse(AdviceSources.accept(new Card("技能","菲奥娜","26.10 专用机制","对照","本地",fiora,null),
                cards,"26.12"));
    }

    @Test void rejectsConflictMissingCaseOrIncorrectSource() throws Exception {
        var service = new GameKnowledge(new KnowledgeIndex(new ObjectMapper(), () -> { throw new UnsatisfiedLinkError(); }));
        for (var q : List.of("26.11 和 26.12 高手案例","26．11 高手案例","这个版本的破绽","经济差如何计算","沃利贝尔被动")) {
            var answer = service.advise(context,hit,null,q);
            assertTrue(answer.cards().isEmpty());
            assertTrue(answer.status().contains("未知"));
        }
        var bad = new TradeAgent.Example(context,fiora,"00:15","向后撤");
        assertTrue(service.advise(context,hit,bad,"高手案例").cards().isEmpty());
        var wrong = new TradeAgent.Example(context,"https://www.youtube.com/watch?v=1CeMTXdm-ZE","00:15","26.11 专用");
        assertTrue(service.advise(context,hit,wrong,"高手案例").cards().isEmpty());
        assertEquals("KEYWORD",service.advise(context,hit,null,"剑姬破绽").mode());
        assertTrue(service.advise(context,hit.from(DamageAnalysis.Origin.UNAVAILABLE),null,"剑姬破绽").cards().isEmpty());
    }
}
