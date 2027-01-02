package local.lolproject.replay;

import dev.langchain4j.agent.tool.Tool;
import java.util.*;
import org.springframework.stereotype.Component;
import static local.lolproject.replay.KnowledgeIndex.Card;

@Component
class GameKnowledge {
    record Advice(String mode, List<Card> cards, String status) {}
    private final KnowledgeIndex index;

    GameKnowledge(KnowledgeIndex index) { this.index = index; }

    static Advice unknown() {
        return new Advice("SKIPPED", List.of(), "建议未知。画面证据不足，知识库不能代替命中证据。");
    }

    Advice advise(TradeAgent.Context context, DamageAnalysis.Result result, TradeAgent.Example example) {
        return advise(context, result, example, "");
    }

    @Tool("按已核对的伤害结果和手填对线条件检索本地知识，附来源；不修改伤害判断")
    public Advice advise(TradeAgent.Context context, DamageAnalysis.Result result, TradeAgent.Example example, String focus) {
        if (result.origin() == DamageAnalysis.Origin.UNAVAILABLE || "未知".equals(result.cause())
                || result.times().size() < 2) return unknown();
        boolean minions = result.cause().contains("小兵");
        var heroes = new HashSet<>(List.of(KnowledgeRanker.canonical(context.hero()), KnowledgeRanker.canonical(context.opponent())));
        heroes.remove("");
        var corpus = index.bundled();
        var scope = AdviceScope.parse(focus, context.patch(), heroes, corpus);
        if (scope.reject()) return new Advice("SKIPPED", List.of(), "建议未知。版本、英雄或问题超出已有证据。");
        String question = focus.isBlank() ? context.hero() + "对线" + context.opponent() + context.lane() + result.cause()
                + (minions ? "敌方小兵转火集火弹道攻击目标" : "技能换血强势期") : focus;
        var hits = scope.wantsCase() ? new KnowledgeIndex.Hits("CASE", List.of())
                : index.search(question, heroes, minions || !context.lane().isBlank());
        var selected = new ArrayList<Card>();
        var categories = new HashSet<String>();
        for (var card : hits.cards()) {
            if (!AdviceSources.accept(card, corpus, context.patch()) || (!focus.isBlank() && !scope.relevant(card))) continue;
            if (card.category().equals("兵线")) {
                if (!Objects.equals(card.condition(), minions ? "小兵" : context.lane())) continue;
            }
            if (categories.add(card.category())) selected.add(card);
            if (!focus.isBlank()) break;
        }
        if ((focus.isBlank() || scope.wantsCase()) && example != null && context.equals(example.context())
                && AdviceSources.example(example, !focus.isBlank()) && !context.patch().isBlank()
                && !context.hero().isBlank() && !context.opponent().isBlank() && !context.lane().isBlank()) {
            selected.add(new Card("高手案例", context.hero(), example.action(),
                    "对照双方站位与撤退路线，不能据此判断本局操作。",
                    "案例库 · " + context.patch() + " · " + example.timestamp(), example.source(), "精确匹配"));
        }
        if (selected.isEmpty()) return new Advice("SKIPPED",List.of(),"建议未知。没有可核对的知识或匹配案例。");
        long time = result.contactMs() == null ? result.times().getFirst() : result.contactMs();
        String status = "从 %02d:%02d.%03d 回看%s，重点核对%s。英雄和位置以手填信息为准，技能状态与等级未知。"
                .formatted(time / 60000, time / 1000 % 60, time % 1000, result.cause(),
                        selected.getFirst().hero() + selected.getFirst().category());
        if (!focus.isBlank()) return new Advice(hits.mode(), List.copyOf(selected), status
                + (scope.wantsCase() ? "" : " 仅供核对通用机制，具体版本数值未知。"));
        if (!categories.contains("兵线")) status += " 兵线建议未知。";
        if (!categories.contains("技能")) status += " 英雄技能与强势期未知。";
        if (selected.size() == categories.size()) status += " 匹配案例未知。";
        return new Advice(hits.mode(), List.copyOf(selected), status);
    }
}
