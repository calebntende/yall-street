package com.neueda.leap.insights;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/** What a rule (or the neural network) says about the portfolio right now. */
public record InsightResult(
        String ruleKey,
        String category,
        String severity,
        String source,
        String title,
        String message,
        String recommendation,
        Double metric,
        Double threshold,
        Map<String, Object> evidence) {

    public static final String RULE_BASED = "RULE_BASED";
    public static final String NEURAL_NETWORK = "NEURAL_NETWORK";
    private static final ObjectMapper JSON = new ObjectMapper();

    public static int severityRank(String severity) {
        return switch (severity) {
            case "CRITICAL" -> 3;
            case "WARNING" -> 2;
            default -> 1;
        };
    }

    public String evidenceJson() {
        try {
            return JSON.writeValueAsString(evidence == null ? Map.of() : evidence);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }
}
