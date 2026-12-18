package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.OrderHistory;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderEventRecorderTest {

    private final OutboxService outbox = mock(OutboxService.class);
    private final OrderEventRecorder recorder = new OrderEventRecorder(outbox);

    private static OrderHistory executed() {
        return OrderHistory.executed(42L, "BUY", "AAPL", new BigDecimal("2"), new BigDecimal("100.0000"),
                new BigDecimal("200.0000"), LocalDateTime.of(2026, 12, 3, 10, 0), LocalDateTime.of(2026, 12, 3, 10, 0, 1));
    }

    @Test
    void doesNothingWhenKafkaIsDisabled() {
        when(outbox.enabled()).thenReturn(false);

        recorder.executed(executed(), "c-1", 12L);

        verify(outbox, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void tradeExecutedEventIsKeyedByAccountWithTheEventIdAsOutboxId() {
        when(outbox.enabled()).thenReturn(true);

        recorder.executed(executed(), "c-1", 12L);

        ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).append(eq(Topics.TRADES_EXECUTED), eq("42"), eq(TradeExecutedEvent.TYPE),
                id.capture(), payload.capture());
        TradeExecutedEvent event = (TradeExecutedEvent) payload.getValue();
        assertEquals(id.getValue(), event.eventId());
        assertEquals(TradeExecutedEvent.SCHEMA_VERSION, event.schemaVersion());
        assertEquals(TradeExecutedEvent.TYPE, event.eventType());
        assertEquals(12L, event.tradeId());
        assertNull(event.orderId());
        assertEquals(42L, event.accountId());
        assertEquals(42L, event.userId());
        assertEquals("AAPL", event.stockSymbol());
        assertEquals(TradeExecutedEvent.TradeType.BUY, event.tradeType());
        assertEquals(new BigDecimal("100.0000"), event.executionPrice());
        assertEquals(new BigDecimal("200.0000"), event.totalAmount());
        assertEquals("USD", event.currency());
        assertNotNull(event.executionTimestamp());
        assertEquals("c-1", event.correlationId());
    }

    @Test
    void placedEventIsPendingForQueuedOrdersAndReceivedOtherwise() {
        when(outbox.enabled()).thenReturn(true);
        OrderHistory queued = OrderHistory.pending(42L, "BUY", "AAPL", BigDecimal.ONE, LocalDateTime.now());

        recorder.placed("alice", null, queued, OrderEvent.ORIGIN_PLACEMENT);
        recorder.placed("alice", "c-1", executed(), OrderEvent.ORIGIN_PLACEMENT);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox, org.mockito.Mockito.times(2)).append(eq(Topics.ORDERS_PLACED), eq("42"),
                eq(OrderEvent.PLACED), any(), payload.capture());
        assertEquals("PENDING", ((OrderEvent) payload.getAllValues().get(0)).status());
        assertNull(((OrderEvent) payload.getAllValues().get(0)).clientOrderId());
        assertEquals("RECEIVED", ((OrderEvent) payload.getAllValues().get(1)).status());
    }

    @Test
    void rejectedEventCarriesTheReasonAndOrigin() {
        when(outbox.enabled()).thenReturn(true);
        OrderHistory rejected = OrderHistory.rejected(42L, "BUY", "AAPL", BigDecimal.ONE, null, null,
                LocalDateTime.now(), "INSUFFICIENT_FUNDS", "Not enough cash");

        recorder.rejected("alice", "c-2", rejected, OrderEvent.ORIGIN_SCHEDULED);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).append(eq(Topics.ORDERS_REJECTED), eq("42"), eq(OrderEvent.REJECTED), any(), payload.capture());
        OrderEvent event = (OrderEvent) payload.getValue();
        assertEquals("INSUFFICIENT_FUNDS", event.rejectionCode());
        assertEquals("SCHEDULED", event.origin());
    }

    @Test
    void cancelledEventGoesToItsOwnTopic() {
        when(outbox.enabled()).thenReturn(true);
        OrderHistory queued = OrderHistory.pending(42L, "SELL", "AAPL", BigDecimal.ONE, LocalDateTime.now());
        queued.markCancelled();

        recorder.cancelled("alice", null, queued);

        verify(outbox).append(eq(Topics.ORDERS_CANCELLED), eq("42"), eq(OrderEvent.CANCELLED), any(), any());
    }

    @Test
    void payloadsSerializeToJsonWithStableFieldNames() throws Exception {
        when(outbox.enabled()).thenReturn(true);
        recorder.executed(executed(), "c-1", 12L);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).append(eq(Topics.TRADES_EXECUTED), any(), any(), any(), payload.capture());

        var tree = new ObjectMapper().findAndRegisterModules().valueToTree(payload.getValue());

        for (String field : new String[] {"eventId", "eventType", "schemaVersion", "tradeId", "orderId", "accountId", "userId",
                "stockSymbol", "tradeType", "quantity", "executionPrice", "totalAmount", "currency",
                "executionTimestamp", "correlationId"}) {
            org.junit.jupiter.api.Assertions.assertTrue(tree.has(field), "missing " + field);
        }
    }
}
