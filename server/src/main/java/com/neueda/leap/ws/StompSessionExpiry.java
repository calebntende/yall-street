package com.neueda.leap.ws;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

/**
 * A JWT is only checked on STOMP CONNECT, so an open socket would outlive its token. This remembers when each
 * session's token expires and closes the socket once it has; the client then reconnects, is rejected with the
 * expired token, and goes offline. Tokens themselves are never stored or logged.
 */
@Component
public class StompSessionExpiry {

    private static final Logger log = LoggerFactory.getLogger(StompSessionExpiry.class);

    private final Clock clock;
    private final Map<String, WebSocketSession> sockets = new ConcurrentHashMap<>();
    private final Map<String, Instant> expiries = new ConcurrentHashMap<>();

    public StompSessionExpiry(Clock clock) {
        this.clock = clock;
    }

    /** Called on a successful CONNECT. */
    public void track(String sessionId, Instant expiresAt) {
        if (sessionId != null && expiresAt != null) expiries.put(sessionId, expiresAt);
    }

    /** Tracks open sockets so {@link #sweep} can close them by session id. */
    public WebSocketHandlerDecoratorFactory decorator() {
        return delegate -> new WebSocketHandlerDecorator(delegate) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sockets.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                sockets.remove(session.getId());
                expiries.remove(session.getId());
                super.afterConnectionClosed(session, status);
            }
        };
    }

    @Scheduled(fixedDelayString = "${app.websocket.expiry-sweep-ms:15000}")
    void sweep() {
        sweep(clock.instant());
    }

    int sweep(Instant now) {
        int closed = 0;
        for (Map.Entry<String, Instant> entry : expiries.entrySet()) {
            if (entry.getValue().isAfter(now)) continue;
            expiries.remove(entry.getKey());
            WebSocketSession socket = sockets.remove(entry.getKey());
            if (socket == null) continue;
            log.info("Closing STOMP session sessionId={} reason=token-expired", entry.getKey());
            try {
                socket.close(CloseStatus.POLICY_VIOLATION.withReason("Token expired"));
                closed++;
            } catch (Exception e) {
                log.debug("Closing expired STOMP session failed: {}", e.getClass().getSimpleName());
            }
        }
        return closed;
    }
}
