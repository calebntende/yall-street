package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Runs every rule; one failing rule is logged and skipped so it cannot block the others. */
@Component
public class InsightEngine {

    private static final Logger log = LoggerFactory.getLogger(InsightEngine.class);

    /** Per-rule result: triggered insights, or an unavailable reason that leaves existing insights alone. */
    public record RuleRun(String ruleId, RuleEvaluation evaluation) {}

    private final List<InsightRule> rules;

    public InsightEngine(List<InsightRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public List<RuleRun> run(InsightContext ctx) {
        List<RuleRun> runs = new ArrayList<>();
        for (InsightRule rule : rules) {
            try {
                runs.add(new RuleRun(rule.id(), rule.evaluate(ctx)));
            } catch (RuntimeException e) {
                log.warn("Insight rule {} failed: {}", rule.id(), e.toString());
                runs.add(new RuleRun(rule.id(), RuleEvaluation.unavailable("Rule evaluation failed.")));
            }
        }
        return runs;
    }

    public List<InsightResult> triggered(List<RuleRun> runs) {
        return runs.stream().flatMap(r -> r.evaluation().triggered().stream()).toList();
    }

    public Set<String> ruleIds() {
        return rules.stream().map(InsightRule::id).collect(java.util.stream.Collectors.toSet());
    }
}
