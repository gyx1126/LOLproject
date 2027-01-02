package local.lolproject.replay;

import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdviceQualityIT {
    record Query(TradeAgent.Context context, String question, String category, String fragment, String ref) {
        boolean negative() { return category.equals("拒答"); }
        boolean supports(KnowledgeIndex.Card card) {
            String url = switch (ref) {
                case "case" -> "https://www.youtube.com/watch?v=1CeMTXdm-ZE";
                case "wave" -> "https://mobalytics.gg/lol/guides/wave-management";
                case "minion" -> "https://wiki.leagueoflegends.com/en-us/Minion";
                default -> "https://www.leagueoflegends.com/en-us/champions/" + ref + "/";
            };
            return category.equals(card.category()) && card.fact().contains(fragment) && url.equals(card.url());
        }
    }

    @Test void measure() throws Exception {
        var mapper = new ObjectMapper();
        var service = new GameKnowledge(new KnowledgeIndex(mapper));
        var cases = mapper.readValue(getClass().getResourceAsStream("/expert-cases.json"), TradeAgent.Example[].class);
        var questions = new ArrayList<Query>();
        var seen = new HashSet<String>();
        for (String line : Files.readAllLines(Path.of("tests/fixtures/retrieval.tsv"))) seen.add(line.split("\t")[0]);
        for (String line : Files.readAllLines(Path.of("tests/fixtures/advice.psv"))) {
            var p = line.split("[|]");
            assertEquals(8,p.length);
            assertTrue(seen.add(p[4]));
            questions.add(new Query(new TradeAgent.Context(p[3],p[0],p[1],p[2]),p[4],p[5],p[6],p[7]));
        }
        assertTrue(questions.size() >= 30);
        int pos=0, hits=0, refs=0, supported=0, refused=0, missed=0;
        double rr=0;
        var latency = new ArrayList<Long>();
        for (int round=0;round<=5;round++) {
            for (var q : questions) {
                var example = Arrays.stream(cases).filter(c->c.context().equals(q.context())).findFirst().orElse(null);
                var damage = new DamageAnalysis.Result(q.question().contains("小兵") ? "疑似小兵攻击" : "疑似防御塔攻击",
                        "",List.of(100L,500L),List.of(),List.of(),500L);
                long start = System.nanoTime();
                var advice = service.advise(q.context(),damage,example,q.question());
                long elapsed = System.nanoTime()-start;
                assertNotEquals("KEYWORD",advice.mode());
                if (round>0) { latency.add(elapsed); continue; }
                var cards = advice.cards();
                int rank = 0;
                for (int i=0;i<cards.size();i++) {
                    refs++;
                    if (q.supports(cards.get(i))) {
                        supported++;
                        if (rank==0) rank=i+1;
                    }
                }
                if (q.negative()) {
                    if (cards.isEmpty() && advice.status().contains("未知")) refused++;
                } else {
                    pos++;
                    if (cards.isEmpty()) missed++;
                    if (rank>0) rr+=1.0/rank;
                    if (rank>0 && rank<=3) hits++;
                }
                if (q.negative()!=cards.isEmpty() || !q.negative() && rank==0)
                    System.out.println("MISS "+questions.indexOf(q)+" "+cards.size());
            }
        }
        Collections.sort(latency);
        System.out.printf(Locale.ROOT,"QUALITY hits=%d/%d mrr=%.5f support=%d/%d reject=%d/%d over=%d p95=%.3f ms%n",
                hits,pos,rr/pos,supported,refs,refused,questions.size()-pos,missed,
                latency.get((int)Math.ceil(latency.size()*0.95)-1)/1e6);
        if (!Boolean.getBoolean("advice.baseline")) {
            assertEquals(pos,hits);
            assertEquals(questions.size()-pos,refused);
            assertEquals(refs,supported);
            assertEquals(0,missed);
        }
    }
}
