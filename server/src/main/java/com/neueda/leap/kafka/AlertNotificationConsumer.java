package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Pushes a triggered alert to the owner on /user/queue/alerts. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class AlertNotificationConsumer {

    public record AlertUpdate(String alertId, String symbol, String direction, BigDecimal targetPrice,
            BigDecimal triggeredPrice, String ts) {}

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final SimpMessagingTemplate messaging;

    public AlertNotificationConsumer(ObjectMapper mapper, ProcessedEvents processed, SimpMessagingTemplate messaging) {
        this.mapper = mapper;
        this.processed = processed;
        this.messaging = messaging;
    }

    @KafkaListener(topics = Topics.ALERTS_TRIGGERED, groupId = Topics.GROUP_ALERT_NOTIFICATIONS)
    @Transactional
    public void onAlert(ConsumerRecord<String, String> record) throws JsonProcessingException {
        AlertTriggeredEvent event = mapper.readValue(record.value(), AlertTriggeredEvent.class);
        if (!processed.firstTime(Topics.GROUP_ALERT_NOTIFICATIONS, event.eventId())) return;
        if (event.username() == null) return;
        messaging.convertAndSendToUser(event.username(), "/queue/alerts", new AlertUpdate(
                String.valueOf(event.alertId()), event.symbol(), event.direction(), event.targetPrice(),
                event.triggeredPrice(), event.occurredAt()));
    }
}
