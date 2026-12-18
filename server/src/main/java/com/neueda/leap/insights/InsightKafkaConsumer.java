package com.neueda.leap.insights;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.kafka.ProcessedEvents;
import com.neueda.leap.kafka.TradeExecutedEvent;
import com.neueda.leap.kafka.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Regenerates a user's portfolio snapshot after each executed trade. Its own consumer group keeps it independent
 * from the realtime trade-insight consumer and order processing.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class InsightKafkaConsumer {

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final InsightService insights;

    public InsightKafkaConsumer(ObjectMapper mapper, ProcessedEvents processed, InsightService insights) {
        this.mapper = mapper;
        this.processed = processed;
        this.insights = insights;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_INSIGHT_REFRESH)
    @Transactional
    public void onTradeExecuted(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        if (!processed.firstTime(Topics.GROUP_INSIGHT_REFRESH, event.eventId().toString())) return;
        insights.refresh(event.userId(), event.executionTimestamp(), "TRADE_EVENT");
    }
}
