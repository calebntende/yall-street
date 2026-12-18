package com.neueda.leap.insights.rules;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when the last 30 days hold at least the minimum trades and exceed the configured multiple of the user's baseline. */
@Component
public class TradingFrequencyRule implements InsightRule {

    @Override public String id() { return "TRADING_FREQUENCY"; }

    @Override public String category() { return "TRADING_ACTIVITY"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        int recent = ctx.snapshot().tradesLast30Days();
        int minTrades = ctx.props().getTradingFrequencyMinTrades();
        if (recent < minTrades) return RuleEvaluation.clear();
        Double baseline = ctx.snapshot().baselineTradesPer30Days();
        if (baseline == null || baseline <= 0) {
            return RuleEvaluation.unavailable("No earlier trading history to compare against.");
        }
        double multiple = ctx.props().getTradingFrequencyMultiple();
        double ratio = recent / baseline;
        if (ratio < multiple) return RuleEvaluation.clear();
        return RuleEvaluation.of(List.of(Rules.result(this, id(), "INFO", "You are trading more often than usual",
                recent + " trades in the last 30 days versus a usual " + String.format("%.1f", baseline) + " ("
                        + String.format("%.1f", ratio) + "x).",
                "Frequent trading can raise costs and emotional decisions; check it is intentional.",
                ratio, multiple, Map.of("tradesLast30Days", recent, "baselinePer30Days", baseline,
                        "multiple", multiple))));
    }
}
