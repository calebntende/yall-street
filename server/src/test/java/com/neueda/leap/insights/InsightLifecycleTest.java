package com.neueda.leap.insights;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InsightLifecycleTest {

    private static final Instant T0 = Instant.parse("2026-06-01T12:00:00Z");

    private final List<Insight> rows = new ArrayList<>();
    private final InsightRepository repository = mock(InsightRepository.class);
    private final InsightProperties props = new InsightProperties();
    private final InsightLifecycle lifecycle = new InsightLifecycle(repository, props);

    @BeforeEach
    void setUp() {
        when(repository.findAllByUserId(anyLong())).thenAnswer(c -> List.copyOf(rows));
        when(repository.save(any(Insight.class))).thenAnswer(c -> {
            Insight i = c.getArgument(0);
            if (!rows.contains(i)) rows.add(i);
            return i;
        });
    }

    private static InsightResult result(String key, String severity, double metric) {
        return new InsightResult(key, "CONCENTRATION", severity, InsightResult.RULE_BASED, "t", "m", null, metric, 0.3,
                Map.of());
    }

    private Insight only() {
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    @Test
    void newConditionCreatesOneActiveUnreadInsightWithExpiry() {
        var out = lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.5)), T0);

        assertEquals(1, out.created());
        assertEquals("ACTIVE", only().getStatus());
        assertEquals(false, only().isRead());
        assertEquals(T0.plus(Duration.ofHours(72)), only().getExpiresAt());
    }

    @Test
    void repeatedEvaluationUpdatesInPlaceWithoutDuplicatesOrUnreading() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);
        only().markRead();

        var out = lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.52)), T0.plusSeconds(60));

        assertEquals(1, out.updated());
        assertEquals(1, rows.size());
        assertTrue(only().isRead(), "a 4% change is not material");
        assertEquals(T0.plusSeconds(60).plus(Duration.ofHours(72)), only().getExpiresAt());
    }

    @Test
    void materialChangeMakesItUnreadAgain() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);
        only().markRead();

        var out = lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.60)), T0.plusSeconds(60));

        assertEquals(1, out.reopened());
        assertEquals(false, only().isRead());
    }

    @Test
    void severityChangeIsMaterial() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);
        only().markRead();

        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "CRITICAL", 0.50)), T0.plusSeconds(60));

        assertEquals(false, only().isRead());
        assertEquals("CRITICAL", only().getSeverity());
    }

    @Test
    void dismissedStaysDismissedUnlessMateriallyChanged() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);
        only().dismiss(T0);

        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.51)), T0.plusSeconds(60));
        assertEquals("DISMISSED", only().getStatus());

        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.80)), T0.plusSeconds(120));
        assertEquals("ACTIVE", only().getStatus());
        assertEquals(false, only().isRead());
    }

    @Test
    void conditionGoingAwayResolvesAndReturningReopensTheSameRow() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);

        var out = lifecycle.reconcile(1, Set.of("R"), List.of(), T0.plusSeconds(60));
        assertEquals(1, out.resolved());
        assertEquals("RESOLVED", only().getStatus());

        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0.plusSeconds(120));
        assertEquals(1, rows.size());
        assertEquals("ACTIVE", only().getStatus());
    }

    @Test
    void perSymbolKeysResolveIndependentlyUnderTheirRule() {
        lifecycle.reconcile(1, Set.of("P"), List.of(result("P:AAPL", "WARNING", 0.4), result("P:MSFT", "WARNING", 0.4)), T0);

        lifecycle.reconcile(1, Set.of("P"), List.of(result("P:AAPL", "WARNING", 0.4)), T0.plusSeconds(60));

        assertEquals("ACTIVE", rows.stream().filter(r -> r.getRuleKey().equals("P:AAPL")).findFirst().get().getStatus());
        assertEquals("RESOLVED", rows.stream().filter(r -> r.getRuleKey().equals("P:MSFT")).findFirst().get().getStatus());
    }

    @Test
    void unavailableRuleLeavesItsInsightAloneUntilItExpires() {
        lifecycle.reconcile(1, Set.of("R"), List.of(result("R", "WARNING", 0.50)), T0);

        lifecycle.reconcile(1, Set.of(), List.of(), T0.plus(Duration.ofHours(1)));
        assertEquals("ACTIVE", only().getStatus());

        var out = lifecycle.reconcile(1, Set.of(), List.of(), T0.plus(Duration.ofHours(73)));
        assertEquals(1, out.expired());
        assertEquals("EXPIRED", only().getStatus());
    }
}
