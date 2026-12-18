package com.neueda.leap.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Writes events to the outbox table inside the caller's transaction; a relay publishes them to Kafka afterwards. */
@Service
public class OutboxService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final boolean enabled;

    public OutboxService(JdbcTemplate jdbc, ObjectMapper mapper, @Value("${app.kafka.enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /** MANDATORY: an event outside a business transaction would be the dual write the outbox exists to prevent. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String key, String eventType, UUID eventId, Object payload) {
        if (!enabled) return;
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Event payload could not be serialized", e);
        }
        jdbc.update("INSERT INTO outbox_events (event_id, topic, message_key, event_type, payload) VALUES (?, ?, ?, ?, ?)",
                eventId, topic, key, eventType, json);
    }
}
