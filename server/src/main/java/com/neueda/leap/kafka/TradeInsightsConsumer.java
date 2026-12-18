package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import java.time.Instant;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Creates and delivers an idempotent conversational insight for each committed trade. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class TradeInsightsConsumer {

    public record TradeInsight(java.util.UUID eventId, String message, Instant generatedAt) {}

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final TradeInsightGenerator generator;
    private final UserRepository users;
    private final SimpMessagingTemplate messaging;

    public TradeInsightsConsumer(
            ObjectMapper mapper,
            ProcessedEvents processed,
            TradeInsightGenerator generator,
            UserRepository users,
            SimpMessagingTemplate messaging) {
        this.mapper = mapper;
        this.processed = processed;
        this.generator = generator;
        this.users = users;
        this.messaging = messaging;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_INSIGHTS)
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        Objects.requireNonNull(event.eventId(), "Trade event eventId is required");
        Objects.requireNonNull(event.tradeId(), "Trade event tradeId is required");
        Long userId = Objects.requireNonNull(event.userId(), "Trade event userId is required");
        if (!processed.firstTime(Topics.GROUP_INSIGHTS, event.eventId().toString())) return;

        User user = users.findById(userId)
                .orElseThrow(() -> new IllegalStateException("Trade event references unknown user " + userId));
        messaging.convertAndSendToUser(user.getUsername(), "/queue/insights",
                new TradeInsight(event.eventId(), generator.generate(event), Instant.now()));
    }
}
