package com.neueda.leap.ws;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/** Pushes price ticks to /topic/prices.{symbol}, at most one per symbol per min-interval; a tick held back is sent by {@link #flushPending()} unless a newer one replaces it. */
@Component
public class PriceStreamer {

    public record PriceTick(String symbol, BigDecimal price, BigDecimal bid, BigDecimal ask, Long volume, long seq, String ts) {}

    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private final long minIntervalMs;
    private final Map<String, AtomicLong> sequences = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSentMs = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> lastPrice = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> pending = new ConcurrentHashMap<>();

    @Autowired
    public PriceStreamer(SimpMessagingTemplate messaging, Clock clock,
            @Value("${app.websocket.price-min-interval-ms:200}") long minIntervalMs) {
        this.messaging = messaging;
        this.clock = clock;
        this.minIntervalMs = minIntervalMs;
    }

    /** Returns true when a message was sent. Unchanged prices and over-rate ticks are skipped. */
    public boolean publish(String symbol, BigDecimal price) {
        long now = clock.millis();
        Long last = lastSentMs.get(symbol);
        if (last != null && now - last < minIntervalMs) {
            pending.put(symbol, price);
            return false;
        }
        pending.remove(symbol);
        BigDecimal previous = lastPrice.get(symbol);
        if (previous != null && previous.compareTo(price) == 0) return false;
        lastSentMs.put(symbol, now);
        lastPrice.put(symbol, price);
        long seq = sequences.computeIfAbsent(symbol, key -> new AtomicLong()).incrementAndGet();
        messaging.convertAndSend("/topic/prices." + symbol,
                new PriceTick(symbol, price, null, null, null, seq, Instant.ofEpochMilli(now).toString()));
        return true;
    }

    /** Sends the newest price that was held back by the rate limit, so a burst never ends on a stale value. */
    @Scheduled(fixedDelayString = "${app.websocket.price-min-interval-ms:200}")
    public void flushPending() {
        long now = clock.millis();
        for (Map.Entry<String, BigDecimal> entry : pending.entrySet()) {
            Long last = lastSentMs.get(entry.getKey());
            if (last == null || now - last >= minIntervalMs) publish(entry.getKey(), entry.getValue());
        }
    }
}
