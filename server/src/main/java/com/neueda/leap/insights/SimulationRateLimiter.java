package com.neueda.leap.insights;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

/** Sliding-window limiter so the (computation-heavy) simulator cannot be used to hammer the server. */
@Component
public class SimulationRateLimiter {

    private final InsightProperties props;
    private final Clock clock;
    private final ConcurrentMap<Long, Deque<Instant>> hits = new ConcurrentHashMap<>();

    public SimulationRateLimiter(InsightProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    /** True when the call is allowed (and counted). */
    public boolean tryAcquire(long userId) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(Duration.ofSeconds(props.getSimulationWindowSeconds()));
        Deque<Instant> window = hits.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) window.pollFirst();
            if (window.size() >= props.getSimulationRequestsPerWindow()) return false;
            window.addLast(now);
            return true;
        }
    }
}
