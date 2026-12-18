package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires for each holding whose latest daily move is at least the configured size, up or down. */
@Component
public class PriceMovementRule implements InsightRule {

    @Override public String id() { return "PRICE_MOVEMENT"; }

    @Override public String category() { return "PRICE_MOVEMENT"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        double limit = ctx.props().getPriceMove();
        List<InsightResult> out = new ArrayList<>();
        for (Holding h : ctx.snapshot().holdings()) {
            Double move = h.dailyChange();
            if (move == null || Math.abs(move) < limit) continue;
            boolean down = move < 0;
            String severity = down ? (Math.abs(move) >= 2 * limit ? "CRITICAL" : "WARNING") : "INFO";
            out.add(Rules.result(this, id() + ":" + h.symbol(), severity,
                    h.symbol() + (down ? " fell " : " rose ") + Rules.pct(Math.abs(move)) + " today",
                    h.symbol() + " moved " + (down ? "-" : "+") + Rules.pct(Math.abs(move))
                            + " on the day, beyond the " + Rules.pct(limit) + " threshold.",
                    down ? "Review whether the move changes your view of this holding." : null,
                    move, limit, Map.of("symbol", h.symbol(), "dailyChange", move, "threshold", limit)));
        }
        return RuleEvaluation.of(out);
    }
}
