package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import java.util.Map;

/** Shared formatting and construction helpers for rules. */
final class Rules {
    private Rules() {}

    static String pct(double fraction) {
        return String.format("%.1f%%", fraction * 100);
    }

    static InsightResult result(InsightRule rule, String key, String severity, String title, String message,
            String recommendation, Double metric, Double threshold, Map<String, Object> evidence) {
        return new InsightResult(key, rule.category(), severity, InsightResult.RULE_BASED, title, message,
                recommendation, metric, threshold, evidence);
    }
}
