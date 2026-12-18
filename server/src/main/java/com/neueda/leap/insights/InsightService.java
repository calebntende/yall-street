package com.neueda.leap.insights;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.insights.NeuralInsightService.NeuralView;
import com.neueda.leap.insights.rules.InsightContext;
import com.neueda.leap.insights.rules.InsightEngine;
import com.neueda.leap.insights.rules.InsightEngine.RuleRun;
import com.neueda.leap.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Computes analytics, rule and neural insights for one user, reconciles them with the stored insights and publishes a
 * light "insights updated" notification. Used by REST (on demand), the Kafka consumer and the local trigger.
 */
@Service
public class InsightService {

    private static final Logger log = LoggerFactory.getLogger(InsightService.class);

    /** What one refresh did; {@code stale} means a newer event was already applied and nothing was changed. */
    public record RefreshResult(boolean stale, InsightLifecycle.Outcome outcome, Instant computedAt) {}

    private final PortfolioSnapshotLoader loader;
    private final PortfolioAnalyticsCalculator calculator;
    private final InsightEngine engine;
    private final NeuralInsightService neural;
    private final InsightLifecycle lifecycle;
    private final AnalyticsSnapshotStore store;
    private final InsightProperties props;
    private final ObjectMapper mapper;
    private final SimpMessagingTemplate messaging;
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public InsightService(PortfolioSnapshotLoader loader, PortfolioAnalyticsCalculator calculator,
            InsightEngine engine, NeuralInsightService neural, InsightLifecycle lifecycle, AnalyticsSnapshotStore store,
            InsightProperties props, ObjectMapper mapper, SimpMessagingTemplate messaging, UserRepository users,
            JdbcTemplate jdbc, Clock clock) {
        this.loader = loader;
        this.calculator = calculator;
        this.engine = engine;
        this.neural = neural;
        this.lifecycle = lifecycle;
        this.store = store;
        this.props = props;
        this.mapper = mapper;
        this.messaging = messaging;
        this.users = users;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Recomputes everything for a user. Events older than the stored result are ignored so a late or replayed
     * event cannot overwrite newer analytics.
     */
    @Transactional
    public RefreshResult refresh(long userId, Instant eventAt, String trigger) {
        // Serialises concurrent refreshes for the same user (REST, Kafka, local trigger) until commit.
        jdbc.query("SELECT pg_advisory_xact_lock(?)", rs -> {}, 7_100_000_000L + userId);
        Optional<AnalyticsSnapshotStore.Stored> stored = store.find(userId);
        if (stored.isPresent() && stored.get().sourceEventAt().isAfter(eventAt)) {
            return new RefreshResult(true, new InsightLifecycle.Outcome(0, 0, 0, 0, 0), stored.get().computedAt());
        }

        Instant now = clock.instant();
        PortfolioSnapshot snapshot = loader.load(userId);
        PortfolioAnalytics analytics = calculator.compute(snapshot);
        List<RuleRun> runs = engine.run(new InsightContext(snapshot, analytics, props));
        NeuralView view = neural.assess(analytics, snapshot);

        List<InsightResult> triggered = new ArrayList<>(engine.triggered(runs));
        Set<String> evaluated = new HashSet<>();
        Map<String, Object> ruleStatus = new LinkedHashMap<>();
        for (RuleRun run : runs) {
            if (!run.evaluation().isUnavailable()) evaluated.add(run.ruleId());
            ruleStatus.put(run.ruleId(), run.evaluation().isUnavailable()
                    ? Map.of("status", "UNAVAILABLE", "reason", run.evaluation().unavailableReason())
                    : Map.of("status", run.evaluation().triggered().isEmpty() ? "CLEAR" : "TRIGGERED"));
        }
        addNeuralInsights(view, triggered, evaluated, ruleStatus);

        InsightLifecycle.Outcome outcome = lifecycle.reconcile(userId, evaluated, triggered, now);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("computedAt", now);
        payload.put("analytics", analytics);
        payload.put("neural", view);
        payload.put("rules", ruleStatus);
        try {
            store.saveIfNewer(userId, mapper.writeValueAsString(payload), analytics.hhi(), eventAt, now);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise analytics", e);
        }
        notifyUser(userId, outcome, now, trigger);
        return new RefreshResult(false, outcome, now);
    }

    private void addNeuralInsights(NeuralView view, List<InsightResult> triggered, Set<String> evaluated,
            Map<String, Object> ruleStatus) {
        if (view.risk() != null) {
            evaluated.add("NN_RISK");
            String severity = NeuralInsightService.severityFor(view.risk().riskClass());
            if (severity != null) {
                double top = view.risk().classScores()[indexOf(view.risk().classLabels(), view.risk().riskClass())];
                triggered.add(new InsightResult("NN_RISK", "RISK_MODEL", severity, InsightResult.NEURAL_NETWORK,
                        "Neural model rates your portfolio " + view.risk().riskClass().replace('_', ' ').toLowerCase(),
                        "The neural network classified the current risk profile as " + view.risk().riskClass()
                                + " (score " + String.format("%.2f", top) + ").",
                        "Compare with the rule-based findings; the model is educational and trained on synthetic data.",
                        top, null, Map.of("riskClass", view.risk().riskClass(), "modelVersion", view.risk().modelVersion(),
                                "agreesWithRules", String.valueOf(view.agreesWithRules()))));
            }
            ruleStatus.put("NN_RISK", Map.of("status", severity == null ? "CLEAR" : "TRIGGERED"));
        } else {
            ruleStatus.put("NN_RISK", Map.of("status", "UNAVAILABLE", "reason", String.valueOf(view.note())));
        }
        if (view.anomaly() != null) {
            evaluated.add("NN_ANOMALY");
            if (view.anomaly().anomalous()) {
                triggered.add(new InsightResult("NN_ANOMALY", "ANOMALY", "WARNING", InsightResult.NEURAL_NETWORK,
                        "Unusual portfolio behaviour detected",
                        "Recent behaviour is unusual compared with the model's training data (reconstruction error "
                                + String.format("%.2f", view.anomaly().reconstructionError()) + " vs threshold "
                                + String.format("%.2f", view.anomaly().threshold()) + ").",
                        "An anomaly is a statistical flag, not proof of a problem.",
                        view.anomaly().anomalyScore(), 1.0, Map.of("reconstructionError", view.anomaly().reconstructionError(),
                                "threshold", view.anomaly().threshold(), "modelVersion", view.anomaly().modelVersion())));
            }
            ruleStatus.put("NN_ANOMALY", Map.of("status", view.anomaly().anomalous() ? "TRIGGERED" : "CLEAR"));
        } else {
            ruleStatus.put("NN_ANOMALY", Map.of("status", "UNAVAILABLE", "reason", "Anomaly model unavailable."));
        }
    }

    private static int indexOf(String[] labels, String label) {
        for (int i = 0; i < labels.length; i++) if (labels[i].equals(label)) return i;
        return 0;
    }

    /** Sends the push only once the data it refers to is committed, so the client's refetch sees it. */
    private void notifyUser(long userId, InsightLifecycle.Outcome outcome, Instant computedAt, String trigger) {
        Runnable send = () -> {
            try {
                users.findById(userId).ifPresent(u -> messaging.convertAndSendToUser(u.getUsername(), "/queue/insights",
                        Map.of("type", "INSIGHTS_UPDATED", "computedAt", computedAt.toString(),
                                "newCount", outcome.newlyVisible(), "trigger", trigger)));
            } catch (RuntimeException e) {
                log.warn("Could not push insights update for user {}: {}", userId, e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { send.run(); }
            });
        } else {
            send.run();
        }
    }

    /** Latest analytics for the user; recomputed when missing or older than the stale window. */
    @Transactional
    public JsonNode currentAnalysis(long userId) {
        Instant now = clock.instant();
        Optional<AnalyticsSnapshotStore.Stored> stored = store.find(userId);
        if (stored.isEmpty() || stored.get().computedAt().plus(Duration.ofSeconds(props.getStaleSeconds())).isBefore(now)) {
            refresh(userId, now, "ON_DEMAND");
            stored = store.find(userId);
        }
        try {
            return stored.isPresent() ? mapper.readTree(stored.get().payload()) : mapper.createObjectNode();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored analytics are unreadable", e);
        }
    }
}
