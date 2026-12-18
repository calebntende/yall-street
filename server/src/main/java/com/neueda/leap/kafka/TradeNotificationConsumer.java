package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.TradeNotificationService;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class TradeNotificationConsumer {

    public record NotificationCreated(String username, TradeNotificationService.Notification notification) {}

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final UserRepository users;
    private final TradeNotificationService notifications;
    private final ApplicationEventPublisher events;

    public TradeNotificationConsumer(
            ObjectMapper mapper,
            ProcessedEvents processed,
            UserRepository users,
            TradeNotificationService notifications,
            ApplicationEventPublisher events) {
        this.mapper = mapper;
        this.processed = processed;
        this.users = users;
        this.notifications = notifications;
        this.events = events;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_TRADE_NOTIFICATIONS)
    @Transactional
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent trade = mapper.readValue(record.value(), TradeExecutedEvent.class);
        Objects.requireNonNull(trade.eventId(), "Trade event eventId is required");
        Long userId = Objects.requireNonNull(trade.userId(), "Trade event userId is required");
        Objects.requireNonNull(trade.tradeId(), "Trade event tradeId is required");
        Objects.requireNonNull(trade.orderId(), "Trade event orderId is required");
        Objects.requireNonNull(trade.executionTimestamp(), "Trade event executionTimestamp is required");
        if (!processed.firstTime(Topics.GROUP_TRADE_NOTIFICATIONS, trade.eventId().toString())) return;

        User user = users.findById(userId)
                .orElseThrow(() -> new IllegalStateException("Trade event references unknown user " + userId));
        TradeNotificationService.Notification notification = notifications.persist(userId, trade);
        if (notification != null) events.publishEvent(new NotificationCreated(user.getUsername(), notification));
    }
}
