package com.neueda.leap.assistant;

import com.neueda.leap.assistant.EntityExtractor.Entities;
import com.neueda.leap.assistant.IntentClassifier.Intent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Turns computed facts into plain-English answers using fixed templates. Nothing here invents data. */
@Component
public class ResponseGenerator {

    static final String UNSUPPORTED = "I'm Y'all Street Insights, a rule-based assistant, and I can't answer that one. "
            + "I can explain your portfolio's performance and allocation, compare changes since your last transaction, "
            + "rank your best and worst holdings, compare it with the market, look up a stock's history, compare stocks, "
            + "and define common financial terms.";

    private static final List<String> STARTERS = List.of("How is my portfolio performing?", "How concentrated is my portfolio?",
            "How does my portfolio compare to the S&P 500?", "What changed in my portfolio since my last transaction?");

    @SuppressWarnings("unchecked")
    public String answer(QueryHandler.Result r, Entities entities) {
        if (r.error() != null) return r.error();
        Map<String, Object> f = r.facts();
        return switch (r.intent()) {
            case PORTFOLIO_CHANGES -> portfolioChanges(f);
            case PORTFOLIO_PERFORMANCE -> performance(f);
            case BENCHMARK_COMPARISON -> benchmark(f);
            case BEST_WORST -> bestWorst(f);
            case ALLOCATION -> allocation(f);
            case STOCK_HISTORY -> history(f);
            case STOCK_COMPARISON -> comparison(f);
            case GLOSSARY -> f.get("term") + ": " + f.get("definition");
            default -> UNSUPPORTED;
        };
    }

    public List<String> followUps(Intent intent) {
        List<String> out = switch (intent) {
            case PORTFOLIO_CHANGES -> List.of("How is my portfolio performing?", "Which holdings changed the most?", "How concentrated is my portfolio?");
            case PORTFOLIO_PERFORMANCE -> List.of("Which holdings are my best and worst?", "How does my portfolio compare to the S&P 500?", "How concentrated is my portfolio?");
            case BENCHMARK_COMPARISON -> List.of("Which holdings are my best and worst today?", "How is my portfolio performing?", "What is a benchmark?");
            case BEST_WORST -> List.of("How is my portfolio allocated?", "How is my portfolio performing?", "Which holdings moved the most today?");
            case ALLOCATION -> List.of("Which holdings are my best and worst?", "What is diversification?", "How is my portfolio performing?");
            case STOCK_HISTORY -> List.of("Show it over 1 year", "How does my portfolio compare to the Nasdaq?", "What is volatility?");
            case STOCK_COMPARISON -> List.of("Compare them over 1 year", "How is my portfolio performing?", "What is max drawdown?");
            case GLOSSARY -> List.of("What is volatility?", "What does diversification mean?", "How is my portfolio allocated?");
            default -> STARTERS;
        };
        return new ArrayList<>(out);
    }

    private static String performance(Map<String, Object> f) {
        StringBuilder b = new StringBuilder("Your account is worth ").append(money(f.get("totalValue"))).append(" (").append(money(f.get("cash")))
                .append(" cash, ").append(f.get("positionCount")).append(" positions). Today it is ").append(signedMoney(f.get("dailyChange")))
                .append(" (").append(pct(f.get("dailyChangePercent"))).append("). Compared with what you paid, your holdings are ")
                .append(signedMoney(f.get("totalGainLossVsCost"))).append(" (").append(pct(f.get("totalGainLossPercent"))).append(").");
        if (Boolean.TRUE.equals(f.get("incomplete"))) b.append(" Some holdings have no current price and are left out of these figures.");
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static String portfolioChanges(Map<String, Object> f) {
        List<Map<String, Object>> changes = (List<Map<String, Object>>) f.get("positions");
        StringBuilder b = new StringBuilder("Since your last transaction (")
                .append(f.get("lastTransaction")).append("), your account value is ")
                .append(signedMoney(f.get("totalChange"))).append(" to ")
                .append(money(f.get("currentTotal"))).append(". Cash changed ")
                .append(signedMoney(f.get("cashChange"))).append(" and invested holdings changed ")
                .append(signedMoney(f.get("equityChange"))).append(". Position changes: ");
        if (changes.isEmpty()) b.append("no holding values changed.");
        for (int i = 0; i < changes.size(); i++) {
            Map<String, Object> row = changes.get(i);
            b.append(i > 0 ? "; " : "")
                    .append(row.get("symbol")).append(' ')
                    .append(row.get("quantityChange")).append(" shares, value ")
                    .append(signedMoney(row.get("valueChange")));
        }
        return b.append('.').toString();
    }

    @SuppressWarnings("unchecked")
    private static String benchmark(Map<String, Object> f) {
        List<Map<String, Object>> idx = (List<Map<String, Object>>) f.get("indices");
        StringBuilder b = new StringBuilder("The market is ").append(String.valueOf(f.get("marketStatus")).toLowerCase(Locale.ROOT)).append(". ");
        if (f.containsKey("portfolioDailyPercent")) {
            double mine = ((Number) f.get("portfolioDailyPercent")).doubleValue();
            Map<String, Object> first = idx.get(0);
            double theirs = ((Number) first.get("changePercent")).doubleValue();
            double diff = Math.round((mine - theirs) * 100) / 100.0;
            b.append("Today your portfolio is ").append(pct(mine)).append(" and ").append(first.get("name")).append(" is ").append(pct(theirs)).append(", so you are ")
                    .append(diff == 0 ? "level with it" : String.format(Locale.US, "%.2f points %s it", Math.abs(diff), diff > 0 ? "ahead of" : "behind")).append(". ");
        }
        if (idx.size() > 1 || !f.containsKey("portfolioDailyPercent")) {
            b.append("Index moves today: ");
            for (int i = 0; i < idx.size(); i++) b.append(i > 0 ? ", " : "").append(idx.get(i).get("name")).append(' ').append(pct(idx.get(i).get("changePercent")));
            b.append(". ");
        }
        if (f.containsKey("benchmarkRangeReturn")) {
            b.append("Over ").append(f.get("range")).append(", ").append(f.get("rangeBenchmark")).append(" returned ").append(pct(f.get("benchmarkRangeReturn")))
                    .append(". I can only compare your portfolio with the market on today's move. ");
        }
        return b.append("Index figures come from ETF proxies (SPY, DIA, QQQ, IWM).").toString();
    }

    @SuppressWarnings("unchecked")
    private static String bestWorst(Map<String, Object> f) {
        List<Map<String, Object>> ranked = (List<Map<String, Object>>) f.get("ranked");
        Map<String, Object> best = ranked.get(0);
        Map<String, Object> worst = ranked.get(ranked.size() - 1);
        if (ranked.size() == 1) return "Your only holding, " + best.get("symbol") + ", is " + pct(best.get("percent")) + " " + f.get("basis") + ".";
        StringBuilder b = new StringBuilder("Ranked ").append(f.get("basis")).append(", your best holding is ").append(best.get("symbol")).append(" (")
                .append(pct(best.get("percent"))).append(") and your worst is ").append(worst.get("symbol")).append(" (").append(pct(worst.get("percent"))).append(").");
        if (ranked.size() > 2) {
            b.append(" Full ranking: ");
            for (int i = 0; i < ranked.size() && i < 10; i++) b.append(i > 0 ? ", " : "").append(ranked.get(i).get("symbol")).append(' ').append(pct(ranked.get(i).get("percent")));
            b.append('.');
        }
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static String allocation(Map<String, Object> f) {
        List<Map<String, Object>> top = (List<Map<String, Object>>) f.get("positions");
        StringBuilder b = new StringBuilder("Across ").append(f.get("positionCount")).append(" positions, your largest holdings are ");
        for (int i = 0; i < top.size(); i++) b.append(i > 0 ? ", " : "").append(top.get(i).get("symbol")).append(' ').append(plain(top.get(i).get("weight"))).append('%');
        return b.append(". Cash is ").append(plain(f.get("cashPercent"))).append("% of the account and ").append(f.get("largestSymbol")).append(" alone is ")
                .append(plain(f.get("largestPositionPercent"))).append("%. Your concentration index is ").append(plain(f.get("concentrationIndex")))
                .append(" (1.0 means a single holding), so the portfolio is ").append(f.get("level")).append(".").toString();
    }

    private static String history(Map<String, Object> f) {
        StringBuilder b = new StringBuilder();
        String name = f.get("name") == null ? String.valueOf(f.get("symbol")) : f.get("name") + " (" + f.get("symbol") + ")";
        b.append(name).append(" is at ").append(money(f.get("endPrice")));
        if (f.get("dailyChangePercent") != null) b.append(", ").append(pct(f.get("dailyChangePercent"))).append(" today");
        b.append(". Over ").append(f.get("range")).append(approx(f)).append(" it moved from ").append(money(f.get("startPrice"))).append(" to ").append(money(f.get("endPrice")))
                .append(" (").append(pct(f.get("returnPercent"))).append("), with a high of ").append(money(f.get("high"))).append(", a low of ").append(money(f.get("low")))
                .append(" and a maximum drawdown of ").append(plain(f.get("maxDrawdownPercent"))).append("%.");
        if (Boolean.TRUE.equals(f.get("simulated"))) b.append(" Prices for this symbol are simulated.");
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static String comparison(Map<String, Object> f) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) f.get("comparison");
        StringBuilder b = new StringBuilder("Over ").append(f.get("range")).append(approx(f)).append(": ");
        Map<String, Object> best = rows.get(0);
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = rows.get(i);
            b.append(i > 0 ? "; " : "").append(r.get("symbol")).append(" returned ").append(pct(r.get("returnPercent"))).append(" (volatility ")
                    .append(plain(r.get("volatilityPercent"))).append("%, max drawdown ").append(plain(r.get("maxDrawdownPercent"))).append("%)");
            if (((Number) r.get("returnPercent")).doubleValue() > ((Number) best.get("returnPercent")).doubleValue()) best = r;
        }
        b.append(". ").append(best.get("symbol")).append(" performed best.");
        if (f.get("unavailable") != null) b.append(" No history was available for ").append(String.join(", ", (List<String>) f.get("unavailable"))).append(".");
        return b.toString();
    }

    private static String approx(Map<String, Object> f) {
        return Boolean.TRUE.equals(f.get("approximate")) ? " (nearest supported window)" : "";
    }

    private static double d(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private static String money(Object o) {
        return String.format(Locale.US, "$%,.2f", d(o));
    }

    private static String signedMoney(Object o) {
        return (d(o) < 0 ? "down " : "up ") + String.format(Locale.US, "$%,.2f", Math.abs(d(o)));
    }

    private static String pct(Object o) {
        return String.format(Locale.US, "%+.2f%%", d(o));
    }

    private static String plain(Object o) {
        return String.format(Locale.US, "%.2f", d(o));
    }
}
