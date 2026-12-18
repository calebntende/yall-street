package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Publishes committed trades to the admin-only STOMP destination. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class AdminTradeActivityConsumer {

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final SimpMessagingTemplate messaging;

    public AdminTradeActivityConsumer(ObjectMapper mapper, ProcessedEvents processed,
            SimpMessagingTemplate messaging) {
        this.mapper = mapper;
        this.processed = processed;
        this.messaging = messaging;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_ADMIN_TRADING)
    @Transactional
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        if (!processed.firstTime(Topics.GROUP_ADMIN_TRADING, event.eventId().toString())) return;
        messaging.convertAndSend("/topic/admin/trades", event);
    }
}
