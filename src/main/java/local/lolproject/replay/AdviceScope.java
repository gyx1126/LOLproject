package local.lolproject.replay;

import java.util.*;
import java.util.regex.Pattern;
import static local.lolproject.replay.KnowledgeIndex.Card;

/** Explicit questions require topical evidence beyond the selected champion's name. */
record AdviceScope(String topic, Set<String> named, boolean wantsCase, boolean reject) {
    private static final Pattern PATCH = Pattern.compile("[0-9]+[.．][0-9]+");
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "出装|装备|符文|胜率|坐标|打野|预测|改动|加强|削弱|数值|百分|多少秒|秒数|精确|几秒|多少钱|具体伤害|加点|皮肤|刷新时间");

    static boolean compatible(String text, String patch) {
        var matcher = PATCH.matcher(text);
        while (matcher.find()) {
            if (!matcher.group().replace('．','.').equals(patch)) return false;
        }
        return true;
    }

    static AdviceScope parse(String focus, String patch, Set<String> heroes, List<Card> corpus) {
        String text = KnowledgeRanker.normalize(focus.strip());
        boolean wantsCase = text.contains("案例") || text.contains("高手");
        boolean reject = UNSUPPORTED.matcher(text).find() || text.contains("补丁") || text.contains("更新");
        if (!compatible(text,patch) || !wantsCase && PATCH.matcher(text).find()) reject = true;
        if (!wantsCase && text.contains("版本")) reject = true;
        var named = new HashSet<String>();
        for (var card : corpus) {
            if (!card.hero().isEmpty() && text.contains(card.hero())) named.add(card.hero());
        }
        for (var name : named) text = text.replace(name,"");
        return new AdviceScope(text, named, wantsCase, reject || !heroes.containsAll(named));
    }

    private static final Set<String> COMMON = Set.of("英雄","技能","什么","是否","怎么","可以","攻击","对方","时间","影响");

    boolean relevant(Card card) {
        if (!named.isEmpty() && !named.contains(card.hero())) return false;
        String evidence = card.fact() + " " + card.check();
        for (int i=1; i<topic.length(); i++) {
            String term = topic.substring(i-1,i+1);
            if (!COMMON.contains(term)
                    && evidence.contains(term)) return true;
        }
        return false;
    }
}
