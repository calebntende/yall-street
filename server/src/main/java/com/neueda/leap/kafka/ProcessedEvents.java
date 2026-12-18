package com.neueda.leap.kafka;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Consumer-side deduplication: the insert and the side effect share one transaction, so a redelivery is a no-op. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class ProcessedEvents {

    private final JdbcTemplate jdbc;

    public ProcessedEvents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** True the first time this consumer sees the event id. A malformed id throws and goes to the dead-letter topic. */
    public boolean firstTime(String consumer, String eventId) {
        UUID id = UUID.fromString(eventId);
        return jdbc.update("INSERT INTO processed_events (consumer, event_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                consumer, id) == 1;
    }
}
