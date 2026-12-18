package com.neueda.leap.kafka;

import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.service.MarketHoursService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Turns order state changes into outbox events. Does nothing unless Kafka is enabled. */
@Component
public class OrderEventRecorder {

    private final OutboxService outbox;

    public OrderEventRecorder(OutboxService outbox) {
        this.outbox = outbox;
    }

    /** Every order that gets a history row is announced once, whatever its outcome. */
    public void placed(String username, String clientOrderId, OrderHistory order, String origin) {
        record(Topics.ORDERS_PLACED, OrderEvent.PLACED, username, clientOrderId, order, origin,
                "PENDING".equals(order.getStatus()) ? "PENDING" : "RECEIVED");
    }

    public void executed(OrderHistory order, String clientOrderId, Long tradeId) {
        if (!outbox.enabled()) return;
        UUID eventId = UUID.randomUUID();
        TradeExecutedEvent event = new TradeExecutedEvent(
                eventId, TradeExecutedEvent.TYPE, TradeExecutedEvent.SCHEMA_VERSION, tradeId,
                order.getId(), order.getUserId(), order.getUserId(), order.getSymbol(),
                TradeExecutedEvent.TradeType.valueOf(order.getSide()), order.getQuantity(),
                order.getUnitPrice(), order.getTotalValue(), "USD",
                order.getExecutedAt().atZone(MarketHoursService.MARKET_ZONE).toInstant(),
                clientOrderId == null ? eventId.toString() : clientOrderId,
                order.getOrderType(), order.getLimitPrice());
        outbox.append(Topics.TRADES_EXECUTED, String.valueOf(order.getUserId()), TradeExecutedEvent.TYPE,
                eventId, event);
    }

    public void rejected(String username, String clientOrderId, OrderHistory order, String origin) {
        record(Topics.ORDERS_REJECTED, OrderEvent.REJECTED, username, clientOrderId, order, origin, "REJECTED");
    }

    public void cancelled(String username, String clientOrderId, OrderHistory order) {
        record(Topics.ORDERS_CANCELLED, OrderEvent.CANCELLED, username, clientOrderId, order,
                OrderEvent.ORIGIN_PLACEMENT, "CANCELLED");
    }

    private void record(String topic, String type, String username, String clientOrderId, OrderHistory order,
            String origin, String status) {
        if (!outbox.enabled()) return;
        UUID eventId = UUID.randomUUID();
        OrderEvent event = new OrderEvent(
                eventId.toString(), type, OrderEvent.SCHEMA_VERSION, Instant.now().toString(), origin,
                order.getId(), clientOrderId, order.getUserId(), username, order.getSymbol(), order.getSide(),
                order.getQuantity(), order.getUnitPrice(), order.getTotalValue(), status,
                order.getRejectionCode(), order.getRejectionReason(),
                order.getExecutedAt() == null ? null : order.getExecutedAt().toString(),
                order.getOrderType(), order.getLimitPrice());
        // Keyed by user so one user's events stay ordered; balances are per user.
        outbox.append(topic, String.valueOf(order.getUserId()), type, eventId, event);
    }
}
