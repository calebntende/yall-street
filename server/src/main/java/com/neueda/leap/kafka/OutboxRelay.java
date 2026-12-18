package com.neueda.leap.kafka;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import java.nio.charset.StandardCharsets;

/**
 * Publishes unsent outbox rows in id order. Rows are locked with SKIP LOCKED so several instances never send the
 * same row, and a failed send stops the batch so per-key ordering is kept. Delivery is at-least-once.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long SEND_TIMEOUT_SECONDS = 10;

    public record Row(long id, UUID eventId, String topic, String key, String eventType, String payload) {}

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final int batchSize;
    private final int retentionDays;

    public OutboxRelay(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka,
            @Value("${app.kafka.relay.batch-size:100}") int batchSize,
            @Value("${app.kafka.relay.retention-days:7}") int retentionDays) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.batchSize = batchSize;
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${app.kafka.relay.interval-ms:500}")
    @Transactional
    public void relay() {
        for (Row row : fetchPending()) {
            try {
                kafka.send(record(row)).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                jdbc.update("UPDATE outbox_events SET sent_at = now() WHERE id = ?", row.id());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                String message = String.valueOf(e.getMessage());
                jdbc.update("UPDATE outbox_events SET attempts = attempts + 1, last_error = ? WHERE id = ?",
                        message.substring(0, Math.min(500, message.length())), row.id());
                log.warn("Outbox event {} could not be published; will retry: {}", row.eventId(), message);
                return;
            }
        }
    }

    @Scheduled(cron = "${app.kafka.relay.cleanup-cron:0 15 3 * * *}")
    public void deleteOldSentRows() {
        jdbc.update("DELETE FROM outbox_events WHERE sent_at IS NOT NULL AND sent_at < now() - make_interval(days => ?)",
                retentionDays);
    }

    List<Row> fetchPending() {
        return jdbc.query(
                "SELECT id, event_id, topic, message_key, event_type, payload FROM outbox_events "
                        + "WHERE sent_at IS NULL ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED",
                (rs, n) -> new Row(rs.getLong("id"), rs.getObject("event_id", UUID.class), rs.getString("topic"),
                        rs.getString("message_key"), rs.getString("event_type"), rs.getString("payload")),
                batchSize);
    }

    static ProducerRecord<String, String> record(Row row) {
        ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.key(), row.payload());
        record.headers().add(new RecordHeader("event-id", row.eventId().toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("event-type", row.eventType().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("schema-version",
                String.valueOf(TradeExecutedEvent.TYPE.equals(row.eventType())
                        ? TradeExecutedEvent.SCHEMA_VERSION : OrderEvent.SCHEMA_VERSION)
                        .getBytes(StandardCharsets.UTF_8)));
        return record;
    }
}
