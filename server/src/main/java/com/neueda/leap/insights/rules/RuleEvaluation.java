package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import java.util.List;

/**
 * Outcome of one rule. {@code unavailableReason} non-null means the rule could not be evaluated (missing data); the
 * engine then leaves that rule's existing insights untouched instead of resolving them.
 */
public record RuleEvaluation(List<InsightResult> triggered, String unavailableReason) {

    public static RuleEvaluation clear() {
        return new RuleEvaluation(List.of(), null);
    }

    public static RuleEvaluation of(List<InsightResult> triggered) {
        return new RuleEvaluation(List.copyOf(triggered), null);
    }

    public static RuleEvaluation unavailable(String reason) {
        return new RuleEvaluation(List.of(), reason);
    }

    public boolean isUnavailable() {
        return unavailableReason != null;
    }
}
