package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Copies every order and alert event into the append-only audit_log table. The event id is the primary key, so
 * redelivery or an offset-reset replay inserts nothing new.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class AuditConsumer {

    static final String INSERT = "INSERT INTO audit_log (event_id, topic, message_key, event_type, payload, occurred_at, "
            + "kafka_partition, kafka_offset) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING";

    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;

    public AuditConsumer(ObjectMapper mapper, JdbcTemplate jdbc) {
        this.mapper = mapper;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = {Topics.ORDERS_PLACED, Topics.ORDERS_FILLED, Topics.ORDERS_REJECTED,
            Topics.ORDERS_CANCELLED, Topics.TRADES_EXECUTED, Topics.ALERTS_TRIGGERED}, groupId = Topics.GROUP_AUDIT)
    public void onEvent(ConsumerRecord<String, String> record) throws JsonProcessingException {
        store(record);
    }

    /** Returns the rows inserted: 1 for a new event, 0 for a duplicate. */
    int store(ConsumerRecord<String, String> record) throws JsonProcessingException {
        JsonNode node = mapper.readTree(record.value());
        UUID eventId = UUID.fromString(node.path("eventId").asText());
        String occurredAt = node.path("occurredAt").asText(node.path("executionTimestamp").asText(null));
        return jdbc.update(INSERT, eventId, record.topic(), record.key(), node.path("eventType").asText(),
                record.value(), occurredAt == null ? null : Timestamp.from(Instant.parse(occurredAt)),
                record.partition(), record.offset());
    }
}
