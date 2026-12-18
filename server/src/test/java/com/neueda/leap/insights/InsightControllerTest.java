package com.neueda.leap.insights;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

class InsightControllerTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    private final InsightService service = mock(InsightService.class);
    private final InsightRepository insights = mock(InsightRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final WhatIfService whatIf = mock(WhatIfService.class);
    private final InsightProperties props = new InsightProperties();
    private final SimulationRateLimiter limiter = new SimulationRateLimiter(props, Clock.fixed(NOW, ZoneOffset.UTC));
    private final Authentication alice = mock(Authentication.class);
    private InsightController controller;

    @BeforeEach
    void setUp() {
        controller = new InsightController(service, insights, users, whatIf, limiter,
                new NeuralInsightService(mock(com.neueda.leap.insights.ml.ModelInferenceService.class)),
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);
        when(alice.getName()).thenReturn("alice");
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
    }

    private static Insight insight(String key, String category, String severity, Instant at) {
        InsightResult r = new InsightResult(key, category, severity, InsightResult.RULE_BASED, "title " + key, "msg",
                null, 0.5, 0.3, Map.of("k", "v"));
        return new Insight(1L, r, at, at.plusSeconds(3600));
    }

    @Test
    void feedSortsBySeverityThenRecencyAndAppliesFilters() {
        when(insights.findAllByUserIdOrderByUpdatedAtDesc(1L)).thenReturn(List.of(
                insight("A", "CASH", "INFO", NOW.plusSeconds(30)),
                insight("B", "CONCENTRATION", "CRITICAL", NOW),
                insight("C", "CONCENTRATION", "WARNING", NOW.plusSeconds(10))));

        var all = controller.feed(alice, null, null, "ACTIVE");
        var concentration = controller.feed(alice, "CONCENTRATION", null, "ACTIVE");
        var critical = controller.feed(alice, null, "CRITICAL", "ACTIVE");

        assertEquals(List.of("B", "C", "A"), all.stream().map(InsightController.InsightView::ruleKey).toList());
        assertEquals(2, concentration.size());
        assertEquals(1, critical.size());
        assertEquals("v", all.get(0).evidence().get("k").asText());
    }

    @Test
    void feedRejectsUnknownFilterValues() {
        for (Runnable bad : List.<Runnable>of(
                () -> controller.feed(alice, "NOPE", null, "ACTIVE"),
                () -> controller.feed(alice, null, "LOUD", "ACTIVE"),
                () -> controller.feed(alice, null, null, "WHATEVER"))) {
            assertEquals(HttpStatus.BAD_REQUEST,
                    HttpStatus.valueOf(assertThrows(ResponseStatusException.class, bad::run).getStatusCode().value()));
        }
    }

    @Test
    void readAndDismissOnlyWorkOnTheCallersOwnInsights() {
        when(insights.findByIdAndUserId(99L, 1L)).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, HttpStatus.valueOf(
                assertThrows(ResponseStatusException.class, () -> controller.dismiss(alice, 99L)).getStatusCode().value()));
        assertEquals(HttpStatus.NOT_FOUND, HttpStatus.valueOf(
                assertThrows(ResponseStatusException.class, () -> controller.markRead(alice, 99L)).getStatusCode().value()));
        verify(insights, never()).save(any());
    }

    @Test
    void dismissMarksTheInsightDismissedAndRead() {
        Insight i = insight("A", "CASH", "INFO", NOW);
        when(insights.findByIdAndUserId(5L, 1L)).thenReturn(Optional.of(i));
        when(insights.save(i)).thenReturn(i);

        var view = controller.dismiss(alice, 5L);

        assertEquals("DISMISSED", view.status());
        assertEquals(true, view.read());
    }

    @Test
    void simulationsAreRateLimitedPerUser() {
        for (int i = 0; i < props.getSimulationRequestsPerWindow(); i++) controller.simulate(alice, null);

        var ex = assertThrows(ResponseStatusException.class, () -> controller.simulate(alice, null));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, HttpStatus.valueOf(ex.getStatusCode().value()));
    }

    @Test
    void unknownUsersAreUnauthorized() {
        Authentication ghost = mock(Authentication.class);
        when(ghost.getName()).thenReturn("ghost");
        when(users.findByUsername("ghost")).thenReturn(Optional.empty());

        var ex = assertThrows(ResponseStatusException.class, () -> controller.feed(ghost, null, null, "ACTIVE"));

        assertEquals(HttpStatus.UNAUTHORIZED, HttpStatus.valueOf(ex.getStatusCode().value()));
    }
}
