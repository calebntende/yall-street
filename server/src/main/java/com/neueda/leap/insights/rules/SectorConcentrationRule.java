package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import com.neueda.leap.insights.PortfolioAnalytics.SectorView;
import com.neueda.leap.insights.PortfolioAnalyticsCalculator;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when one single-company sector exceeds the configured share of invested value. */
@Component
public class SectorConcentrationRule implements InsightRule {

    @Override public String id() { return "SECTOR_CONCENTRATION"; }

    @Override public String category() { return "CONCENTRATION"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        if (ctx.analytics().empty()) return RuleEvaluation.clear();
        if (ctx.analytics().maxSectorWeight() == null) {
            return RuleEvaluation.unavailable("Sector information is not available for these holdings.");
        }
        double limit = ctx.props().getSectorConcentration();
        for (SectorView s : ctx.analytics().sectors()) {
            if (PortfolioAnalyticsCalculator.UNCLASSIFIED.equals(s.sector())
                    || PortfolioAnalyticsCalculator.FUND_SECTOR.equals(s.sector())) continue;
            if (s.weight() <= limit) break;
            String severity = s.weight() >= 0.80 ? "CRITICAL" : "WARNING";
            return RuleEvaluation.of(java.util.List.of(Rules.result(this, id(), severity,
                    s.sector() + " sector concentration",
                    "Your " + s.sector() + " holdings are " + Rules.pct(s.weight()) + " of invested value, above the "
                            + Rules.pct(limit) + " guideline.",
                    "Consider spreading investments across more sectors.",
                    s.weight(), limit, Map.of("sector", s.sector(), "weight", s.weight(), "limit", limit))));
        }
        return RuleEvaluation.clear();
    }
}
