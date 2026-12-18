package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.PriceAlert;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PriceAlertRepository;
import com.neueda.leap.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evaluates active price alerts against prices.ticks. Each alert flips ACTIVE to TRIGGERED with one conditional
 * UPDATE, so it fires once even with several consumers or a redelivered tick, and its event goes through the outbox.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class PriceAlertConsumer {

    private final ObjectMapper mapper;
    private final PriceAlertRepository alerts;
    private final UserRepository users;
    private final OutboxService outbox;

    public PriceAlertConsumer(ObjectMapper mapper, PriceAlertRepository alerts, UserRepository users, OutboxService outbox) {
        this.mapper = mapper;
        this.alerts = alerts;
        this.users = users;
        this.outbox = outbox;
    }

    @KafkaListener(topics = Topics.PRICES_TICKS, groupId = Topics.GROUP_ALERTS)
    @Transactional
    public void onTick(ConsumerRecord<String, String> record) throws JsonProcessingException {
        evaluate(mapper.readValue(record.value(), PriceTickEvent.class));
    }

    int evaluate(PriceTickEvent tick) {
        int fired = 0;
        for (PriceAlert alert : alerts.findCrossed(tick.symbol(), tick.price())) {
            if (alerts.trigger(alert.getId(), tick.price(), LocalDateTime.now()) != 1) continue;
            UUID eventId = UUID.randomUUID();
            String username = users.findById(alert.getUserId()).map(User::getUsername).orElse(null);
            outbox.append(Topics.ALERTS_TRIGGERED, String.valueOf(alert.getUserId()), AlertTriggeredEvent.TYPE, eventId,
                    new AlertTriggeredEvent(eventId.toString(), AlertTriggeredEvent.TYPE, OrderEvent.SCHEMA_VERSION,
                            Instant.now().toString(), alert.getId(), alert.getUserId(), username, alert.getSymbol(),
                            alert.getDirection(), alert.getTargetPrice(), tick.price()));
            fired++;
        }
        return fired;
    }
}
