package com.neueda.leap.insights.rules;

/** One portfolio check. {@link #id()} is the rule-key prefix; per-symbol rules append ":SYMBOL" to it. */
public interface InsightRule {

    String id();

    String category();

    RuleEvaluation evaluate(InsightContext ctx);
}
