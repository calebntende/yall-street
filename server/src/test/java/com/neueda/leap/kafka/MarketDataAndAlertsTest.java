package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.PriceAlert;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PriceAlertRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

class MarketDataAndAlertsTest {

    static final class MutableClock extends Clock {
        long now = 1_000_000;
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    }

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final MutableClock clock = new MutableClock();
    private final PriceTickProducer producer = new PriceTickProducer(kafka, mapper, clock);

    @Test
    void unchangedPricesAreNotPublishedAgain() {
        when(kafka.send(eq(Topics.PRICES_TICKS), eq("AAPL"), any())).thenReturn(CompletableFuture.completedFuture(null));

        assertTrue(producer.publish("AAPL", new BigDecimal("10.00")));
        assertTrue(producer.publish("AAPL", new BigDecimal("10.0000")), "same value is handled without a send");
        assertTrue(producer.publish("AAPL", new BigDecimal("10.05")));

        verify(kafka, times(2)).send(eq(Topics.PRICES_TICKS), eq("AAPL"), any());
    }

    @Test
    void tickIsKeyedBySymbolAndCarriesPriceAndTimestamp() throws Exception {
        when(kafka.send(eq(Topics.PRICES_TICKS), eq("MSFT"), any())).thenReturn(CompletableFuture.completedFuture(null));

        producer.publish("MSFT", new BigDecimal("5.5"));

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(Topics.PRICES_TICKS), eq("MSFT"), json.capture());
        PriceTickEvent tick = mapper.readValue(json.getValue(), PriceTickEvent.class);
        assertEquals("MSFT", tick.symbol());
        assertEquals(new BigDecimal("5.5"), tick.price());
        assertEquals(Instant.ofEpochMilli(clock.now).toString(), tick.ts());
    }

    @Test
    void failedSendPausesKafkaAndTheCallerFallsBackUntilItResumes() {
        when(kafka.send(eq(Topics.PRICES_TICKS), any(), any())).thenThrow(new org.apache.kafka.common.errors.TimeoutException("down"));

        assertFalse(producer.publish("AAPL", new BigDecimal("10")), "caller must push directly");
        assertFalse(producer.publish("MSFT", new BigDecimal("20")), "paused: no new send attempt");
        verify(kafka, times(1)).send(eq(Topics.PRICES_TICKS), any(), any());

        clock.now += 6_000;
        org.mockito.Mockito.reset(kafka);
        when(kafka.send(eq(Topics.PRICES_TICKS), any(), any())).thenReturn(CompletableFuture.completedFuture(null));
        assertTrue(producer.publish("AAPL", new BigDecimal("10")));
    }

    private final PriceAlertRepository alerts = mock(PriceAlertRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final PriceAlertConsumer alertConsumer = new PriceAlertConsumer(mapper, alerts, users, outbox);

    private static PriceAlert above(BigDecimal target) {
        return new PriceAlert(42L, "AAPL", "ABOVE", target, LocalDateTime.now());
    }

    @Test
    void crossedAlertFiresOnceThroughTheOutbox() {
        PriceAlert alert = above(new BigDecimal("100"));
        User user = mock(User.class);
        when(user.getUsername()).thenReturn("alice");
        when(users.findById(42L)).thenReturn(Optional.of(user));
        when(alerts.findCrossed("AAPL", new BigDecimal("101"))).thenReturn(List.of(alert));
        when(alerts.trigger(any(), any(), any())).thenReturn(1);

        int fired = alertConsumer.evaluate(new PriceTickEvent("AAPL", new BigDecimal("101"), "ts"));

        assertEquals(1, fired);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).append(eq(Topics.ALERTS_TRIGGERED), eq("42"), eq(AlertTriggeredEvent.TYPE), any(), payload.capture());
        AlertTriggeredEvent event = (AlertTriggeredEvent) payload.getValue();
        assertEquals("alice", event.username());
        assertEquals(new BigDecimal("101"), event.triggeredPrice());
        assertEquals(new BigDecimal("100"), event.targetPrice());
    }

    @Test
    void alertAlreadyTriggeredByAnotherConsumerIsNotAnnouncedTwice() {
        when(alerts.findCrossed(any(), any())).thenReturn(List.of(above(new BigDecimal("100"))));
        when(alerts.trigger(any(), any(), any())).thenReturn(0);

        assertEquals(0, alertConsumer.evaluate(new PriceTickEvent("AAPL", new BigDecimal("101"), "ts")));

        verify(outbox, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void tickRecordIsParsedAndEvaluated() throws Exception {
        when(alerts.findCrossed(any(), any())).thenReturn(List.of());

        alertConsumer.onTick(new ConsumerRecord<>(Topics.PRICES_TICKS, 0, 0L, "AAPL",
                mapper.writeValueAsString(new PriceTickEvent("AAPL", new BigDecimal("99"), "ts"))));

        verify(alerts).findCrossed("AAPL", new BigDecimal("99"));
    }

    @Test
    void triggeredAlertIsPushedToTheOwnerOnceAndDuplicatesAreIgnored() throws Exception {
        ProcessedEvents processed = mock(ProcessedEvents.class);
        org.springframework.messaging.simp.SimpMessagingTemplate messaging =
                mock(org.springframework.messaging.simp.SimpMessagingTemplate.class);
        AlertNotificationConsumer notifier = new AlertNotificationConsumer(mapper, processed, messaging);
        String json = mapper.writeValueAsString(new AlertTriggeredEvent("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0002",
                AlertTriggeredEvent.TYPE, 1, "2026-12-03T15:00:00Z", 9L, 42L, "alice", "AAPL", "ABOVE",
                new BigDecimal("100"), new BigDecimal("101")));
        when(processed.firstTime(eq(Topics.GROUP_ALERT_NOTIFICATIONS), any())).thenReturn(true, false);

        notifier.onAlert(new ConsumerRecord<>(Topics.ALERTS_TRIGGERED, 0, 0L, "42", json));
        notifier.onAlert(new ConsumerRecord<>(Topics.ALERTS_TRIGGERED, 0, 1L, "42", json));

        verify(messaging, times(1)).convertAndSendToUser(eq("alice"), eq("/queue/alerts"),
                any(AlertNotificationConsumer.AlertUpdate.class));
    }

    @Test
    void tickConsumerHandsTheTickToThePriceStreamer() throws Exception {
        com.neueda.leap.ws.PriceStreamer streamer = mock(com.neueda.leap.ws.PriceStreamer.class);
        PriceTickConsumer consumer = new PriceTickConsumer(mapper, streamer);

        consumer.onTick(new ConsumerRecord<>(Topics.PRICES_TICKS, 0, 0L, "AAPL",
                mapper.writeValueAsString(new PriceTickEvent("AAPL", new BigDecimal("12.34"), "ts"))));

        verify(streamer).publish("AAPL", new BigDecimal("12.34"));
    }
}
