package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when a holding's volume is at least the configured multiple of its average. Needs volume data. */
@Component
public class UnusualVolumeRule implements InsightRule {

    @Override public String id() { return "UNUSUAL_VOLUME"; }

    @Override public String category() { return "VOLUME"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        Map<String, Double> ratios = ctx.snapshot().volumeRatios();
        if (ratios == null || ratios.isEmpty()) {
            return RuleEvaluation.unavailable("The market data provider supplies no volume data.");
        }
        double limit = ctx.props().getVolumeMultiple();
        List<InsightResult> out = new ArrayList<>();
        ratios.forEach((symbol, ratio) -> {
            if (ratio == null || ratio < limit) return;
            out.add(Rules.result(this, id() + ":" + symbol, "INFO", symbol + " is trading on unusual volume",
                    symbol + " volume is " + String.format("%.1f", ratio) + "x its average (threshold "
                            + String.format("%.1f", limit) + "x).",
                    null, ratio, limit, Map.of("symbol", symbol, "volumeRatio", ratio, "threshold", limit)));
        });
        return RuleEvaluation.of(out);
    }
}
