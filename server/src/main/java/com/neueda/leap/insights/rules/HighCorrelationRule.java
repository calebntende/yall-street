package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.PortfolioAnalytics.CorrelationMatrix;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when any pair of holdings has historical return correlation above the configured level. */
@Component
public class HighCorrelationRule implements InsightRule {

    @Override public String id() { return "HIGH_CORRELATION"; }

    @Override public String category() { return "DIVERSIFICATION"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        CorrelationMatrix m = ctx.analytics().correlation();
        if (m == null || m.symbols().size() < 2) {
            return RuleEvaluation.unavailable("Not enough price history to compute correlations.");
        }
        double limit = ctx.props().getHighCorrelation();
        List<Map<String, Object>> pairs = new ArrayList<>();
        double max = -1;
        for (int i = 0; i < m.symbols().size(); i++) {
            for (int j = i + 1; j < m.symbols().size(); j++) {
                Double c = m.matrix()[i][j];
                if (c == null || c <= limit) continue;
                pairs.add(Map.of("a", m.symbols().get(i), "b", m.symbols().get(j), "correlation", c));
                max = Math.max(max, c);
            }
        }
        if (pairs.isEmpty()) return RuleEvaluation.clear();
        pairs.sort((x, y) -> Double.compare((Double) y.get("correlation"), (Double) x.get("correlation")));
        Map<String, Object> top = pairs.get(0);
        return RuleEvaluation.of(List.of(Rules.result(this, id(), "WARNING", "Highly correlated holdings",
                pairs.size() + " pair(s) move closely together; the strongest is " + top.get("a") + "/" + top.get("b")
                        + " at " + String.format("%.2f", max) + ".",
                "Highly correlated holdings tend to fall together, which reduces diversification.",
                max, limit, Map.of("pairs", pairs.subList(0, Math.min(5, pairs.size())), "threshold", limit))));
    }
}
