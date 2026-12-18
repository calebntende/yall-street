package com.neueda.leap.insights;

import static com.neueda.leap.insights.TestPortfolios.holding;
import static com.neueda.leap.insights.TestPortfolios.props;
import static com.neueda.leap.insights.TestPortfolios.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.neueda.leap.insights.ml.ModelInferenceService;
import com.neueda.leap.insights.ml.RiskAssessment;
import com.neueda.leap.insights.rules.CashConcentrationRule;
import com.neueda.leap.insights.rules.InsightEngine;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class InsightServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    private final PortfolioSnapshotLoader loader = mock(PortfolioSnapshotLoader.class);
    private final InsightLifecycle lifecycle = mock(InsightLifecycle.class);
    private final AnalyticsSnapshotStore store = mock(AnalyticsSnapshotStore.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ModelInferenceService models = mock(ModelInferenceService.class);
    private InsightService service;

    @BeforeEach
    void setUp() {
        InsightProperties props = props();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        service = new InsightService(loader, new PortfolioAnalyticsCalculator(props),
                new InsightEngine(List.of(new CashConcentrationRule())), new NeuralInsightService(models), lifecycle,
                store, props, mapper, messaging, users, mock(JdbcTemplate.class), clock);
        User user = mock(User.class);
        when(user.getUsername()).thenReturn("alice");
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(store.find(7L)).thenReturn(Optional.empty());
        when(lifecycle.reconcile(anyLong(), anySet(), anyList(), any()))
                .thenReturn(new InsightLifecycle.Outcome(1, 0, 0, 0, 0));
        // 900 cash of 1000 total: the cash rule fires.
        when(loader.load(7L)).thenReturn(snapshot(900, List.of(holding("AAPL", 1, 100, 100, null, "Technology")), Map.of()));
    }

    @Test
    void refreshReconcilesPersistsAndNotifiesTheOwner() {
        var result = service.refresh(7L, NOW, "TRADE_EVENT");

        assertEquals(false, result.stale());
        ArgumentCaptor<List<InsightResult>> triggered = ArgumentCaptor.forClass(List.class);
        verify(lifecycle).reconcile(eq(7L), anySet(), triggered.capture(), eq(NOW));
        assertEquals("CASH_CONCENTRATION", triggered.getValue().get(0).ruleKey());
        verify(store).saveIfNewer(eq(7L), any(), any(), eq(NOW), eq(NOW));
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/insights"),
                eq(Map.of("type", "INSIGHTS_UPDATED", "computedAt", NOW.toString(), "newCount", 1, "trigger", "TRADE_EVENT")));
    }

    @Test
    void anOlderEventThanTheStoredResultIsIgnored() {
        when(store.find(7L)).thenReturn(Optional.of(new AnalyticsSnapshotStore.Stored("{}", 0.5, NOW, NOW)));

        var result = service.refresh(7L, NOW.minusSeconds(30), "TRADE_EVENT");

        assertTrue(result.stale());
        verify(loader, never()).load(anyLong());
        verify(lifecycle, never()).reconcile(anyLong(), anySet(), anyList(), any());
        verify(store, never()).saveIfNewer(anyLong(), any(), any(), any(), any());
        verify(messaging, never()).convertAndSendToUser(any(), any(), any(Object.class));
    }

    @Test
    void rulesStillWorkWhenTheNeuralModelIsUnavailable() {
        when(models.riskModelAvailable()).thenReturn(false);
        when(models.anomalyModelAvailable()).thenReturn(false);

        service.refresh(7L, NOW, "ON_DEMAND");

        ArgumentCaptor<List<InsightResult>> triggered = ArgumentCaptor.forClass(List.class);
        verify(lifecycle).reconcile(eq(7L), anySet(), triggered.capture(), eq(NOW));
        assertEquals(1, triggered.getAllValues().get(0).size());
        assertEquals(InsightResult.RULE_BASED, triggered.getValue().get(0).source());
    }

    @Test
    void aHighNeuralRiskClassBecomesANeuralInsight() {
        RiskAssessment high = new RiskAssessment("HIGH", new double[] {0.05, 0.1, 0.8, 0.05},
                new String[] {"LOW", "MODERATE", "HIGH", "VERY_HIGH"}, new double[10], new double[][] {new double[10]},
                Map.of(), "v1", NOW);
        when(models.riskModelAvailable()).thenReturn(true);
        when(models.assessRisk(any())).thenReturn(Optional.of(high));

        service.refresh(7L, NOW, "ON_DEMAND");

        ArgumentCaptor<List<InsightResult>> triggered = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<java.util.Set<String>> evaluated = ArgumentCaptor.forClass(java.util.Set.class);
        verify(lifecycle).reconcile(eq(7L), evaluated.capture(), triggered.capture(), eq(NOW));
        var nn = triggered.getValue().stream().filter(r -> r.ruleKey().equals("NN_RISK")).findFirst().orElseThrow();
        assertEquals("WARNING", nn.severity());
        assertEquals(InsightResult.NEURAL_NETWORK, nn.source());
        assertTrue(evaluated.getValue().contains("NN_RISK"));
    }
}
