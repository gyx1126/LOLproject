package local.lolproject.replay;

import java.net.URI;
import java.util.*;
import static local.lolproject.replay.KnowledgeIndex.Card;

final class AdviceSources {
    private AdviceSources() {}

    static boolean accept(Card card, List<Card> bundled, String patch) {
        if (bundled.contains(card)) return true;
        // Imported notes must not impersonate a different bundled champion or citation.
        if (card.source().isBlank() || card.fact().isBlank() || card.check().isBlank()) return false;
        if (!AdviceScope.compatible(card.source()+" "+card.fact()+" "+card.check(), patch)) return false;
        boolean matched = false;
        for (var known : bundled) {
            if (known.url().equals(card.url())) {
                if (!known.hero().equals(card.hero())) return false;
                if (known.hero().isEmpty() && !Objects.equals(known.condition(),card.condition())) continue;
                matched = true;
            } else if (known.source().equals(card.source()) || known.fact().equals(card.fact())) return false;
        }
        if (matched) return true;
        try {
            URI uri = URI.create(card.url());
            if (!"https".equals(uri.getScheme()) || uri.getUserInfo()!=null || uri.getPort()!=-1
                    || uri.getHost()==null || uri.getPath().length()<2) return false;
            return switch (uri.getHost()) {
                case "wiki.leagueoflegends.com" -> uri.getPath().startsWith("/en-us/") &&
                        (card.hero().isBlank() || uri.getPath().contains(card.hero()));
                case "mobalytics.gg" -> card.hero().isBlank() && uri.getPath().startsWith("/lol/guides/")
                        && bundled.stream().noneMatch(c -> c.url().equals(card.url()));
                default -> false;
            };
        } catch (IllegalArgumentException e) { return false; }
    }

    static boolean example(TradeAgent.Example example, boolean focused) {
        return example.source()!=null && example.action()!=null && example.timestamp()!=null
                && AdviceScope.compatible(example.action(),example.context().patch())
                && example.timestamp().matches("[0-9]+:[0-5][0-9]") && !example.action().isBlank()
                && (example.source().matches("https://www[.]youtube[.]com/watch[?]v=[A-Za-z0-9_-]{11}")
                    || !focused && !example.source().isBlank() && !example.source().contains(":"));
    }
}
