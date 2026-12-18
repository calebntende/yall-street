package com.neueda.leap.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.neueda.leap.ws.WebSocketLogicTest.MutableClock;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

class WebSocketMetricsTest {

    private final MutableClock clock = new MutableClock();
    private final WebSocketMetrics metrics = new WebSocketMetrics(clock);
    private final Logger logger = (Logger) LoggerFactory.getLogger(WebSocketMetrics.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    private static Message<byte[]> frame(StompCommand command, String session, String subscription) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(session);
        if (subscription != null) accessor.setSubscriptionId(subscription);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private void connect(String session) {
        metrics.connected(new SessionConnectedEvent(this, frame(StompCommand.CONNECTED, session, null)));
    }

    private void disconnect(String session, CloseStatus status) {
        metrics.disconnected(new SessionDisconnectEvent(this, frame(StompCommand.DISCONNECT, session, null), session, status));
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void repeatedDisconnectEventsForOneSessionAreCountedOnce() {
        connect("a");
        connect("b");
        disconnect("a", CloseStatus.GOING_AWAY);
        disconnect("a", CloseStatus.GOING_AWAY);
        disconnect("a", CloseStatus.SESSION_NOT_RELIABLE);
        assertEquals(1, metrics.connections());
        assertEquals(1, messages().stream().filter(m -> m.contains("STOMP disconnected sessionId=a")).count());
    }

    @Test
    void duplicateConnectedEventDoesNotInflateTheCount() {
        connect("a");
        connect("a");
        assertEquals(1, metrics.connections());
    }

    @Test
    void disconnectLogsCodeReasonAndDurationWithoutSecrets() {
        connect("a");
        clock.now += 4_500;
        disconnect("a", CloseStatus.POLICY_VIOLATION.withReason("Token expired"));
        String line = messages().get(messages().size() - 1);
        assertTrue(line.contains("closeReason=Token_expired"));
        connect("b");
        disconnect("b", CloseStatus.POLICY_VIOLATION.withReason("Bearer eyJhbGci"));
        assertFalse(messages().get(messages().size() - 1).contains("eyJ"));
        assertTrue(line.contains("sessionId=a"));
        assertTrue(line.contains("closeCode=1008"));
        assertTrue(line.contains("durationMs=4500"));
        
    }

    @Test
    void sessionSubscriptionsAreReleasedWhenTheSessionEndsWithoutUnsubscribe() {
        connect("a");
        metrics.subscribed(new SessionSubscribeEvent(this, frame(StompCommand.SUBSCRIBE, "a", "s1")));
        metrics.subscribed(new SessionSubscribeEvent(this, frame(StompCommand.SUBSCRIBE, "a", "s1")));
        metrics.subscribed(new SessionSubscribeEvent(this, frame(StompCommand.SUBSCRIBE, "a", "s2")));
        assertEquals(2, metrics.subscriptions());
        metrics.unsubscribed(new SessionUnsubscribeEvent(this, frame(StompCommand.UNSUBSCRIBE, "a", "s2")));
        assertEquals(1, metrics.subscriptions());
        disconnect("a", CloseStatus.NORMAL);
        assertEquals(0, metrics.subscriptions());
    }

    @Test
    void brokerAvailabilityChangesAreLoggedOnceEach() {
        metrics.brokerAvailability(new BrokerAvailabilityEvent(true, this));
        metrics.brokerAvailability(new BrokerAvailabilityEvent(false, this));
        metrics.brokerAvailability(new BrokerAvailabilityEvent(false, this));
        clock.now += 7_000;
        metrics.brokerAvailability(new BrokerAvailabilityEvent(true, this));
        assertTrue(metrics.brokerAvailable());
        assertEquals(2, messages().stream().filter(m -> m.contains("broker relay")).count());
        assertTrue(messages().stream().anyMatch(m -> m.contains("afterUnavailableMs=7000")));
    }
}
