package com.neueda.leap.kafka;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Exposes outbox backlog size and the age of the oldest unsent row; either growing means the relay is stuck. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class OutboxMetrics {

    public OutboxMetrics(MeterRegistry registry, JdbcTemplate jdbc) {
        Gauge.builder("leap.outbox.pending", () -> number(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE sent_at IS NULL", Long.class)))
                .description("Outbox rows not yet published to Kafka").register(registry);
        Gauge.builder("leap.outbox.oldest.age.seconds", () -> number(jdbc.queryForObject(
                "SELECT COALESCE(EXTRACT(EPOCH FROM now() - min(created_at)), 0) FROM outbox_events WHERE sent_at IS NULL",
                Double.class)))
                .description("Age of the oldest unsent outbox row").register(registry);
    }

    private static double number(Number value) {
        return value == null ? 0 : value.doubleValue();
    }
}
