package com.neueda.leap.assistant;

import com.neueda.leap.assistant.EntityExtractor.Entities;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Scores weighted keyword/synonym lists (with typo tolerance) to decide what the user is asking. */
@Component
public class IntentClassifier {

    public enum Intent {
        PORTFOLIO_CHANGES, PORTFOLIO_PERFORMANCE, BENCHMARK_COMPARISON, BEST_WORST, ALLOCATION, STOCK_HISTORY, STOCK_COMPARISON, GLOSSARY, UNKNOWN
    }

    public record Classification(Intent intent, int score) {}

    private static final int MIN_SCORE = 3;
    private static final Pattern DEFINE = Pattern.compile("\\b(what is|what's|whats|what are|what does|define|definition|meaning|mean|explain|explanation)\\b");
    private static final Map<Intent, Map<String, Integer>> KEYWORDS = new EnumMap<>(Intent.class);

    static {
        KEYWORDS.put(Intent.PORTFOLIO_CHANGES, Map.ofEntries(Map.entry("changed", 4), Map.entry("change", 4),
                Map.entry("changes", 4), Map.entry("transaction", 4), Map.entry("transactions", 4),
                Map.entry("trade", 4), Map.entry("trades", 4), Map.entry("since", 3)));
        KEYWORDS.put(Intent.PORTFOLIO_PERFORMANCE, Map.ofEntries(Map.entry("portfolio", 3), Map.entry("performance", 2), Map.entry("return", 2),
                Map.entry("gain", 2), Map.entry("loss", 2), Map.entry("profit", 2), Map.entry("worth", 3), Map.entry("balance", 2), Map.entry("account", 3),
                Map.entry("doing", 1), Map.entry("value", 2), Map.entry("invested", 2), Map.entry("networth", 3), Map.entry("my", 1), Map.entry("money", 2)));
        KEYWORDS.put(Intent.BEST_WORST, Map.ofEntries(Map.entry("best", 4), Map.entry("worst", 4), Map.entry("top", 3), Map.entry("bottom", 3),
                Map.entry("winner", 4), Map.entry("loser", 4), Map.entry("gainer", 4), Map.entry("laggard", 4), Map.entry("leader", 3),
                Map.entry("biggest", 2), Map.entry("mover", 3), Map.entry("movers", 3), Map.entry("performing", 2), Map.entry("strongest", 3), Map.entry("weakest", 3),
                Map.entry("losing", 2), Map.entry("gaining", 2), Map.entry("holdings", 1), Map.entry("stocks", 1), Map.entry("positions", 1)));
        KEYWORDS.put(Intent.ALLOCATION, Map.ofEntries(Map.entry("allocation", 4), Map.entry("allocated", 4), Map.entry("diversification", 4),
                Map.entry("diversified", 4), Map.entry("concentration", 4), Map.entry("concentrated", 4), Map.entry("weight", 3), Map.entry("weights", 3),
                Map.entry("exposure", 3), Map.entry("breakdown", 3), Map.entry("split", 2), Map.entry("balanced", 2), Map.entry("risk", 3), Map.entry("risky", 3),
                Map.entry("cash", 2), Map.entry("mix", 2), Map.entry("distribution", 3), Map.entry("portfolio", 1), Map.entry("heavy", 2)));
        KEYWORDS.put(Intent.STOCK_HISTORY, Map.ofEntries(Map.entry("price", 3), Map.entry("history", 3), Map.entry("historical", 3), Map.entry("performance", 2),
                Map.entry("chart", 2), Map.entry("trend", 2), Map.entry("stock", 2), Map.entry("share", 1), Map.entry("shares", 1), Map.entry("return", 2),
                Map.entry("quote", 3), Map.entry("trading", 2), Map.entry("high", 1), Map.entry("low", 1), Map.entry("drawdown", 2), Map.entry("doing", 2),
                Map.entry("how", 1), Map.entry("perform", 2), Map.entry("worth", 1), Map.entry("moved", 2)));
        KEYWORDS.put(Intent.BENCHMARK_COMPARISON, Map.ofEntries(Map.entry("benchmark", 4), Map.entry("beating", 4), Map.entry("beat", 4), Map.entry("outperform", 4),
                Map.entry("outperforming", 4), Map.entry("underperform", 4), Map.entry("market", 3), Map.entry("index", 3), Map.entry("indices", 3), Map.entry("indexes", 3),
                Map.entry("compare", 1), Map.entry("against", 1), Map.entry("versus", 1), Map.entry("vs", 1), Map.entry("doing", 1)));
    }

    public Classification classify(String message, Entities entities) {
        String text = message.toLowerCase(Locale.ROOT);
        if (entities.symbols().isEmpty() && DEFINE.matcher(text).find() && Glossary.find(text).isPresent()) {
            return new Classification(Intent.GLOSSARY, 10);
        }
        if (entities.symbols().size() >= 2) return new Classification(Intent.STOCK_COMPARISON, 10);

        List<String> tokens = Fuzzy.tokens(text);
        Map<Intent, Integer> scores = new EnumMap<>(Intent.class);
        KEYWORDS.forEach((intent, words) -> {
            int score = 0;
            for (var w : words.entrySet()) {
                if (tokens.stream().anyMatch(t -> Fuzzy.matches(t, w.getKey()))) score += w.getValue();
            }
            scores.put(intent, score);
        });
        boolean hasSymbol = !entities.symbols().isEmpty();
        // A stock-specific question needs a symbol; portfolio and benchmark questions must not be mistaken for one.
        scores.merge(Intent.STOCK_HISTORY, hasSymbol ? 3 : -100, Integer::sum);
        if (entities.benchmark() != null) scores.merge(Intent.BENCHMARK_COMPARISON, 3, Integer::sum);
        if (hasSymbol) scores.merge(Intent.BENCHMARK_COMPARISON, -2, Integer::sum);

        Intent best = Intent.UNKNOWN;
        int bestScore = MIN_SCORE - 1;
        for (Intent intent : List.of(Intent.PORTFOLIO_CHANGES, Intent.BEST_WORST, Intent.ALLOCATION, Intent.BENCHMARK_COMPARISON,
                Intent.STOCK_HISTORY, Intent.PORTFOLIO_PERFORMANCE)) {
            if (scores.get(intent) > bestScore) {
                best = intent;
                bestScore = scores.get(intent);
            }
        }
        return new Classification(best, Math.max(bestScore, 0));
    }
}
