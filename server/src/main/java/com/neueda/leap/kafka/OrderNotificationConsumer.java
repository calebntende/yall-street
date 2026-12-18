package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.ws.OrderEventPublisher.OrderUpdate;
import java.time.LocalDateTime;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pushes order progress to the owner's STOMP queues. It replaces the in-process OrderEventPublisher and also covers
 * orders filled or rejected later by the scheduler, which the old path never announced.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class OrderNotificationConsumer {

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final SimpMessagingTemplate messaging;
    private final UserRepository users;

    public OrderNotificationConsumer(ObjectMapper mapper, ProcessedEvents processed, SimpMessagingTemplate messaging,
            UserRepository users) {
        this.mapper = mapper;
        this.processed = processed;
        this.messaging = messaging;
        this.users = users;
    }

    @KafkaListener(topics = {Topics.ORDERS_PLACED, Topics.ORDERS_REJECTED},
            groupId = Topics.GROUP_NOTIFICATIONS)
    @Transactional
    public void onOrderEvent(ConsumerRecord<String, String> record) throws JsonProcessingException {
        OrderEvent event = mapper.readValue(record.value(), OrderEvent.class);
        if (!processed.firstTime(Topics.GROUP_NOTIFICATIONS, event.eventId())) return;
        handle(event);
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_NOTIFICATIONS)
    @Transactional
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        if (!processed.firstTime(Topics.GROUP_NOTIFICATIONS, event.eventId().toString())) return;
        handle(event);
    }

    void handle(OrderEvent event) {
        if (event.username() == null) return;
        switch (event.eventType()) {
            case OrderEvent.PLACED -> {
                if ("PENDING".equals(event.status())) sendOrder(event, "PENDING");
            }
            // A rejection at placement is already returned to the caller; only a scheduled order needs a push.
            case OrderEvent.REJECTED -> {
                if (OrderEvent.ORIGIN_SCHEDULED.equals(event.origin())) sendOrder(event, "REJECTED");
            }
            default -> { }
        }
    }

    private void sendOrder(OrderEvent event, String status) {
        LocalDateTime executedAt = event.executedAt() == null ? null : LocalDateTime.parse(event.executedAt());
        messaging.convertAndSendToUser(event.username(), "/queue/orders", new OrderUpdate(
                event.clientOrderId(), String.valueOf(event.orderId()), status, event.side(), event.symbol(),
                event.quantity(), event.unitPrice(), event.totalAmount(), executedAt,
                event.orderType() == null ? "MARKET" : event.orderType(), event.limitPrice()));
    }

    void handle(TradeExecutedEvent event) {
        Long userId = Objects.requireNonNull(event.userId(), "Trade event userId is required");
        Objects.requireNonNull(event.tradeId(), "Trade event tradeId is required");
        Objects.requireNonNull(event.orderId(), "Trade event orderId is required");
        Objects.requireNonNull(event.executionTimestamp(), "Trade event executionTimestamp is required");
        User user = users.findById(userId)
                .orElseThrow(() -> new IllegalStateException("Trade event references unknown user " + userId));
        LocalDateTime executedAt = LocalDateTime.ofInstant(event.executionTimestamp(), MarketHoursService.MARKET_ZONE);
        messaging.convertAndSendToUser(user.getUsername(), "/queue/orders", new OrderUpdate(
                event.correlationId(), String.valueOf(event.orderId()), "EXECUTED", event.tradeType().name(), event.stockSymbol(),
                event.quantity(), event.executionPrice(), event.totalAmount(),
                executedAt, event.orderType() == null ? "MARKET" : event.orderType(), event.limitPrice()));
    }
}
