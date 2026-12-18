package com.neueda.leap.assistant;

import com.neueda.leap.assistant.IntentClassifier.Intent;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Optional intent-classification client. Java remains authoritative for all financial calculations. */
@Component
public class PythonInsightsClient {

    private static final Logger log = LoggerFactory.getLogger(PythonInsightsClient.class);
    private static final String CLASSIFY_PATH = "/api/v1/intelligence/classify-intent";

    public record ClassifyIntentRequest(String message) {}
    public record ClassifyIntentResponse(String intent, double confidence, String engine) {}
    public record Classification(Intent intent, double confidence) {}

    private final boolean enabled;
    private final RestClient restClient;

    public PythonInsightsClient(
            @Value("${app.python-intelligence.enabled:false}") boolean enabled,
            RestClient pythonInsightsRestClient) {
        this.enabled = enabled;
        this.restClient = pythonInsightsRestClient;
    }

    public Optional<Classification> classifyIntent(String message) {
        if (!enabled) return Optional.empty();

        try {
            ClassifyIntentResponse response = restClient.post()
                    .uri(CLASSIFY_PATH)
                    .body(new ClassifyIntentRequest(message))
                    .retrieve()
                    .body(ClassifyIntentResponse.class);
            if (response == null || response.intent() == null || !Double.isFinite(response.confidence())
                    || response.confidence() < 0 || response.confidence() > 1) {
                log.warn("Python intent classification returned an invalid response; using Java classification.");
                return Optional.empty();
            }
            try {
                return Optional.of(new Classification(Intent.valueOf(response.intent()), response.confidence()));
            } catch (IllegalArgumentException ex) {
                log.warn("Python intent classification returned an unsupported intent; using Java classification.");
                return Optional.empty();
            }
        } catch (RestClientException ex) {
            log.warn("Python intent classification is unavailable ({}); using Java classification.",
                    ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
