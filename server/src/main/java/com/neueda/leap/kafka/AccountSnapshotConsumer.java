package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.service.IntradayAccountValueService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Refreshes the user's intraday account-value point after a trade commits. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class AccountSnapshotConsumer {

    private final ObjectMapper mapper;
    private final ProcessedEvents processed;
    private final IntradayAccountValueService snapshots;

    public AccountSnapshotConsumer(ObjectMapper mapper, ProcessedEvents processed, IntradayAccountValueService snapshots) {
        this.mapper = mapper;
        this.processed = processed;
        this.snapshots = snapshots;
    }

    @KafkaListener(topics = Topics.TRADES_EXECUTED, groupId = Topics.GROUP_SNAPSHOTS)
    @Transactional
    public void onFilled(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TradeExecutedEvent event = mapper.readValue(record.value(), TradeExecutedEvent.class);
        if (!processed.firstTime(Topics.GROUP_SNAPSHOTS, event.eventId().toString())) return;
        snapshots.captureNow(event.accountId());
    }
}
