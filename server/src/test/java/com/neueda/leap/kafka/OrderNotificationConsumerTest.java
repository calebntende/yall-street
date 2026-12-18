package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.ws.OrderEventPublisher.OrderUpdate;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class OrderNotificationConsumerTest {

    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final OrderNotificationConsumer consumer = new OrderNotificationConsumer(mapper, processed, messaging, users);

    private static OrderEvent event(String type, String status, String origin) {
        return new OrderEvent("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0001", type, 1, "2026-12-03T15:00:00Z", origin, 7L, "c-1",
                42L, "alice", "AAPL", "BUY", new BigDecimal("2"), new BigDecimal("100.0000"),
                new BigDecimal("200.0000"), status, null, null, "2026-12-03T10:00:01");
    }

    private void deliver(OrderEvent event) throws Exception {
        consumer.onOrderEvent(new ConsumerRecord<>("orders.filled", 0, 0L, "42", mapper.writeValueAsString(event)));
    }

    private static TradeExecutedEvent tradeEvent() {
        return new TradeExecutedEvent(UUID.fromString("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0001"),
                TradeExecutedEvent.TYPE, TradeExecutedEvent.SCHEMA_VERSION, 7L, 8L, 42L, 42L, "AAPL",
                TradeExecutedEvent.TradeType.BUY, new BigDecimal("2"), new BigDecimal("100.0000"),
                new BigDecimal("200.0000"), "USD", Instant.parse("2026-12-03T15:00:01Z"), "c-1");
    }

    private void deliver(TradeExecutedEvent event) throws Exception {
        consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0L, "42",
                mapper.writeValueAsString(event)));
    }

    @Test
    void committedTradePushesTheOrderAndAPositionRefresh() throws Exception {
        when(processed.firstTime(eq(Topics.GROUP_NOTIFICATIONS), any())).thenReturn(true);
        when(users.findById(42L)).thenReturn(Optional.of(new User("alice", "alice@example.test", "hash")));

        deliver(tradeEvent());

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/orders"), payload.capture());
        OrderUpdate update = (OrderUpdate) payload.getValue();
        assertEquals("c-1", update.clientOrderId());
        assertEquals("8", update.orderId());
        assertEquals("EXECUTED", update.status());
        assertEquals(new BigDecimal("100.0000"), update.unitPrice());
        verify(messaging, never()).convertAndSendToUser(eq("alice"), eq("/queue/positions"), any());
    }

    @Test
    void redeliveredEventIsIgnored() throws Exception {
        when(processed.firstTime(eq(Topics.GROUP_NOTIFICATIONS), any())).thenReturn(false);

        deliver(tradeEvent());

        verify(messaging, never()).convertAndSendToUser(any(), any(), any());
    }

    @Test
    void pendingPlacementIsPushedButImmediateOnesAreNot() throws Exception {
        when(processed.firstTime(any(), any())).thenReturn(true);

        deliver(event(OrderEvent.PLACED, "PENDING", OrderEvent.ORIGIN_PLACEMENT));
        deliver(event(OrderEvent.PLACED, "RECEIVED", OrderEvent.ORIGIN_PLACEMENT));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(1)).convertAndSendToUser(eq("alice"), eq("/queue/orders"), payload.capture());
        assertEquals("PENDING", ((OrderUpdate) payload.getValue()).status());
    }

    @Test
    void onlyScheduledRejectionsArePushed() throws Exception {
        when(processed.firstTime(any(), any())).thenReturn(true);

        deliver(event(OrderEvent.REJECTED, "REJECTED", OrderEvent.ORIGIN_PLACEMENT));
        verify(messaging, never()).convertAndSendToUser(any(), any(), any());

        deliver(event(OrderEvent.REJECTED, "REJECTED", OrderEvent.ORIGIN_SCHEDULED));
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/orders"), payload.capture());
        assertEquals("REJECTED", ((OrderUpdate) payload.getValue()).status());
    }

    @Test
    void malformedPayloadThrowsSoTheErrorHandlerCanDeadLetterIt() {
        org.junit.jupiter.api.Assertions.assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,
                () -> consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0L, "42", "not json")));
    }
}
