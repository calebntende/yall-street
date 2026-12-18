package com.neueda.leap.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Publishes price changes to prices.ticks (key = symbol). Falls back to direct pushes for a few seconds if Kafka is unreachable. */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class PriceTickProducer {

    private static final Logger log = LoggerFactory.getLogger(PriceTickProducer.class);
    private static final long PAUSE_MS = 5_000;

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Map<String, BigDecimal> lastPublished = new ConcurrentHashMap<>();
    private volatile long pausedUntil;

    public PriceTickProducer(KafkaTemplate<String, String> kafka, ObjectMapper mapper, Clock clock) {
        this.kafka = kafka;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Returns true when Kafka handled the tick (sent, or unchanged); false means the caller should push it directly. */
    public boolean publish(String symbol, BigDecimal price) {
        long now = clock.millis();
        if (now < pausedUntil) return false;
        BigDecimal previous = lastPublished.get(symbol);
        if (previous != null && previous.compareTo(price) == 0) return true;
        try {
            String json = mapper.writeValueAsString(new PriceTickEvent(symbol, price, Instant.ofEpochMilli(now).toString()));
            kafka.send(Topics.PRICES_TICKS, symbol, json).whenComplete((result, error) -> {
                if (error != null) pause(error);
            });
            lastPublished.put(symbol, price);
            return true;
        } catch (Exception e) {
            pause(e);
            return false;
        }
    }

    private void pause(Throwable cause) {
        long resumeAt = clock.millis() + PAUSE_MS;
        if (resumeAt > pausedUntil) {
            pausedUntil = resumeAt;
            log.warn("Kafka price publishing paused for {} ms: {}", PAUSE_MS, cause.toString());
        }
    }
}
