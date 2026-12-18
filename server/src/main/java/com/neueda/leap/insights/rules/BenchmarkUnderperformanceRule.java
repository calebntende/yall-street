package com.neueda.leap.insights.rules;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Fires when portfolio return trails the benchmark by more than the margin over the same window. */
@Component
public class BenchmarkUnderperformanceRule implements InsightRule {

    @Override public String id() { return "BENCHMARK_UNDERPERFORMANCE"; }

    @Override public String category() { return "PERFORMANCE"; }

    @Override
    public RuleEvaluation evaluate(InsightContext ctx) {
        var a = ctx.analytics();
        if (a.portfolioReturn() == null || a.benchmarkReturn() == null) {
            return RuleEvaluation.unavailable("Portfolio or benchmark return could not be computed.");
        }
        double gap = a.benchmarkReturn() - a.portfolioReturn();
        double margin = ctx.props().getBenchmarkMargin();
        if (gap <= margin) return RuleEvaluation.clear();
        return RuleEvaluation.of(List.of(Rules.result(this, id(), gap >= 0.10 ? "WARNING" : "INFO",
                "Trailing " + a.benchmarkSymbol(),
                "Your return of " + Rules.pct(a.portfolioReturn()) + " is behind " + a.benchmarkSymbol() + " ("
                        + Rules.pct(a.benchmarkReturn()) + ") by " + Rules.pct(gap) + " (" + a.performanceBasis() + ").",
                "A broad index fund is a simple reference point for comparison.",
                gap, margin, Map.of("portfolioReturn", a.portfolioReturn(),
                        "benchmarkReturn", a.benchmarkReturn(), "benchmark", a.benchmarkSymbol(),
                        "basis", String.valueOf(a.performanceBasis())))));
    }
}
