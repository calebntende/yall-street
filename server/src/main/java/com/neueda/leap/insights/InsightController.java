package com.neueda.leap.insights;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.neueda.leap.insights.ml.ModelInfo;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Portfolio Intelligence API. Every endpoint is scoped to the authenticated user (see SecurityConfig for /yall/**). */
@RestController
@RequestMapping("/yall/insights")
public class InsightController {

    static final Set<String> CATEGORIES = Set.of("CONCENTRATION", "PRICE_MOVEMENT", "PERFORMANCE", "VOLUME",
            "DIVERSIFICATION", "CASH", "TRADING_ACTIVITY", "RISK_MODEL", "ANOMALY");
    static final Set<String> SEVERITIES = Set.of("INFO", "WARNING", "CRITICAL");
    static final Set<String> STATUSES = Set.of("ACTIVE", "DISMISSED", "RESOLVED", "EXPIRED", "ALL");

    public record InsightView(Long id, String ruleKey, String category, String severity, String source, String title,
            String message, String recommendation, Double metric, Double threshold, JsonNode evidence, String status,
            boolean read, Instant createdAt, Instant updatedAt, Instant expiresAt) {}

    private final InsightService service;
    private final InsightRepository insights;
    private final UserRepository users;
    private final WhatIfService whatIf;
    private final SimulationRateLimiter limiter;
    private final NeuralInsightService neural;
    private final ObjectMapper mapper;
    private final Clock clock;

    public InsightController(InsightService service, InsightRepository insights, UserRepository users,
            WhatIfService whatIf, SimulationRateLimiter limiter, NeuralInsightService neural, ObjectMapper mapper,
            Clock clock) {
        this.service = service;
        this.insights = insights;
        this.users = users;
        this.whatIf = whatIf;
        this.limiter = limiter;
        this.neural = neural;
        this.mapper = mapper;
        this.clock = clock;
    }

    @GetMapping("/overview")
    @Transactional
    public JsonNode overview(Authentication auth) {
        long userId = userId(auth);
        ObjectNode body = ((ObjectNode) service.currentAnalysis(userId)).deepCopy();
        List<Insight> all = insights.findAllByUserId(userId);
        Map<String, Object> counts = new LinkedHashMap<>();
        List<Insight> active = all.stream().filter(i -> Insight.ACTIVE.equals(i.getStatus())).toList();
        counts.put("active", active.size());
        counts.put("unread", active.stream().filter(i -> !i.isRead()).count());
        for (String s : List.of("CRITICAL", "WARNING", "INFO")) {
            counts.put(s.toLowerCase(), active.stream().filter(i -> s.equals(i.getSeverity())).count());
        }
        body.set("insightCounts", mapper.valueToTree(counts));
        return body;
    }

    @GetMapping("/feed")
    @Transactional(readOnly = true)
    public List<InsightView> feed(Authentication auth,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String severity,
            @RequestParam(defaultValue = "ACTIVE") String status) {
        if (category != null && !CATEGORIES.contains(category)) throw bad("Unknown category.");
        if (severity != null && !SEVERITIES.contains(severity)) throw bad("Unknown severity.");
        if (!STATUSES.contains(status)) throw bad("Unknown status.");
        return insights.findAllByUserIdOrderByUpdatedAtDesc(userId(auth)).stream()
                .filter(i -> category == null || category.equals(i.getCategory()))
                .filter(i -> severity == null || severity.equals(i.getSeverity()))
                .filter(i -> "ALL".equals(status) || status.equals(i.getStatus()))
                .sorted(Comparator.comparingInt((Insight i) -> -InsightResult.severityRank(i.getSeverity()))
                        .thenComparing(Insight::getUpdatedAt, Comparator.reverseOrder()))
                .map(this::view).toList();
    }

    @PostMapping("/{id}/read")
    @Transactional
    public InsightView markRead(Authentication auth, @PathVariable long id) {
        Insight i = owned(auth, id);
        i.markRead();
        return view(insights.save(i));
    }

    @PostMapping("/{id}/dismiss")
    @Transactional
    public InsightView dismiss(Authentication auth, @PathVariable long id) {
        Insight i = owned(auth, id);
        i.dismiss(clock.instant());
        return view(insights.save(i));
    }

    @GetMapping("/neural")
    @Transactional
    public Map<String, Object> neuralView(Authentication auth) {
        JsonNode analysis = service.currentAnalysis(userId(auth));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("computedAt", analysis.get("computedAt"));
        out.put("neural", analysis.get("neural"));
        out.put("model", neural.info());
        return out;
    }

    @GetMapping("/model")
    public ModelInfo model() {
        return neural.info();
    }

    @GetMapping("/simulate/scenarios")
    public List<WhatIf.Scenario> scenarios() {
        return WhatIfService.SCENARIOS;
    }

    @PostMapping("/simulate")
    public WhatIf.Response simulate(Authentication auth, @RequestBody(required = false) WhatIf.Request request) {
        long userId = userId(auth);
        if (!limiter.tryAcquire(userId)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many simulations; try again shortly.");
        }
        return whatIf.simulate(userId, request);
    }

    private Insight owned(Authentication auth, long id) {
        return insights.findByIdAndUserId(id, userId(auth))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private long userId(Authentication auth) {
        return users.findByUsername(auth.getName()).map(User::getId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    private InsightView view(Insight i) {
        JsonNode evidence;
        try {
            evidence = mapper.readTree(i.getEvidence());
        } catch (JsonProcessingException e) {
            evidence = mapper.createObjectNode();
        }
        return new InsightView(i.getId(), i.getRuleKey(), i.getCategory(), i.getSeverity(), i.getSource(), i.getTitle(),
                i.getMessage(), i.getRecommendation(), i.getMetricValue(), i.getThresholdValue(), evidence, i.getStatus(),
                i.isRead(), i.getCreatedAt(), i.getUpdatedAt(), i.getExpiresAt());
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
