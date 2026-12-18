package com.neueda.leap.insights.rules;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when cash is above the configured share of total account value. */
@Component
public class CashConcentrationRule implements InsightRule {

    @Override public String id() { return "CASH_CONCENTRATION"; }

    @Override public String category() { return "CASH"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        double limit = ctx.props().getCashConcentration();
        double w = ctx.analytics().cashWeight();
        if (ctx.analytics().totalValue() <= 0 || w <= limit) return RuleEvaluation.clear();
        return RuleEvaluation.of(List.of(Rules.result(this, id(), "INFO", "A large share of your account is cash",
                "Cash is " + Rules.pct(w) + " of total account value, above the " + Rules.pct(limit) + " guideline.",
                "Uninvested cash earns nothing here; hold it deliberately or consider deploying some.",
                w, limit, Map.of("cashWeight", w, "limit", limit))));
    }
}
