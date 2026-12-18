package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import com.neueda.leap.insights.PortfolioAnalytics.HoldingView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires for each holding above the configured share of invested value. Diversified funds are exempt. */
@Component
public class StockConcentrationRule implements InsightRule {

    @Override public String id() { return "STOCK_CONCENTRATION"; }

    @Override public String category() { return "CONCENTRATION"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        double limit = ctx.props().getStockConcentration();
        List<InsightResult> out = new ArrayList<>();
        for (HoldingView h : ctx.analytics().holdings()) {
            if ("Diversified ETF".equals(h.sector()) || h.weight() <= limit) continue;
            String severity = h.weight() >= 0.50 ? "CRITICAL" : "WARNING";
            out.add(Rules.result(this, id() + ":" + h.symbol(), severity, h.symbol() + " is a large position",
                    h.symbol() + " is " + Rules.pct(h.weight()) + " of invested value, above the "
                            + Rules.pct(limit) + " guideline.",
                    "A single stock can dominate results; consider whether this weight is intended.",
                    h.weight(), limit, Map.of("symbol", h.symbol(), "weight", h.weight(), "limit", limit)));
        }
        return RuleEvaluation.of(out);
    }
}
