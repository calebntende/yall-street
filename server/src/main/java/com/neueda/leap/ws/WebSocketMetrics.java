package com.neueda.leap.ws;

import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

/**
 * Connection and subscription counts from session events, which also fire for dropped sockets. State is kept per
 * session id, so repeated or late events for the same session are counted once and memory is bounded by the number of
 * live sessions. Logs carry only the STOMP session id, close code, a sanitized close reason and timings: never tokens,
 * credentials, user names or message payloads.
 */
@Component
public class WebSocketMetrics {

    private static final Logger log = LoggerFactory.getLogger(WebSocketMetrics.class);
    private static final Set<String> SERVER_REASONS = Set.of("Token expired");

    private final Clock clock;
    private final Map<String, Long> connectedAt = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> subscriptionIds = new ConcurrentHashMap<>();
    private final AtomicBoolean brokerAvailable = new AtomicBoolean(true);
    private volatile long brokerChangedAt;

    public WebSocketMetrics(Clock clock) {
        this.clock = clock;
        this.brokerChangedAt = clock.millis();
    }

    public int connections() { return connectedAt.size(); }

    public int subscriptions() { return subscriptionIds.values().stream().mapToInt(Set::size).sum(); }

    public boolean brokerAvailable() { return brokerAvailable.get(); }

    @EventListener
    void connected(SessionConnectedEvent event) {
        String sessionId = sessionId(event.getMessage());
        if (sessionId == null || connectedAt.putIfAbsent(sessionId, clock.millis()) != null) return;
        log.info("STOMP connected sessionId={} connections={} brokerAvailable={}",
                sessionId, connectedAt.size(), brokerAvailable.get());
    }

    @EventListener
    void disconnected(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        subscriptionIds.remove(sessionId);
        Long started = connectedAt.remove(sessionId);
        // Spring can publish more than one disconnect for a session (client DISCONNECT, then socket close).
        if (started == null) {
            log.debug("STOMP disconnect ignored, session already closed sessionId={}", sessionId);
            return;
        }
        CloseStatus status = event.getCloseStatus();
        log.info("STOMP disconnected sessionId={} closeCode={} closeReason={} durationMs={} connections={} brokerAvailable={}",
                sessionId, status == null ? "unknown" : status.getCode(), reason(status),
                clock.millis() - started, connectedAt.size(), brokerAvailable.get());
    }

    @EventListener
    void subscribed(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        if (accessor.getSessionId() == null || accessor.getSubscriptionId() == null) return;
        subscriptionIds.computeIfAbsent(accessor.getSessionId(), id -> ConcurrentHashMap.newKeySet())
                .add(accessor.getSubscriptionId());
    }

    @EventListener
    void unsubscribed(SessionUnsubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        Set<String> ids = accessor.getSessionId() == null ? null : subscriptionIds.get(accessor.getSessionId());
        if (ids != null && accessor.getSubscriptionId() != null) ids.remove(accessor.getSubscriptionId());
    }

    /** Fires only when a STOMP broker relay is configured; logs each availability change once. */
    @EventListener
    void brokerAvailability(BrokerAvailabilityEvent event) {
        boolean available = event.isBrokerAvailable();
        if (brokerAvailable.getAndSet(available) == available) return;
        long now = clock.millis();
        long previousMs = now - brokerChangedAt;
        brokerChangedAt = now;
        if (available) {
            log.info("STOMP broker relay available again afterUnavailableMs={} connections={}", previousMs, connectedAt.size());
        } else {
            log.warn("STOMP broker relay unavailable connections={}", connectedAt.size());
        }
    }

    private static String sessionId(org.springframework.messaging.Message<?> message) {
        return StompHeaderAccessor.wrap(message).getSessionId();
    }

    /** Close reasons can be client-supplied, so only the server's own reasons are logged verbatim. */
    private static String reason(CloseStatus status) {
        if (status == null || status.getReason() == null) return "none";
        return SERVER_REASONS.contains(status.getReason()) ? status.getReason().replace(' ', '_') : "other";
    }
}
