package com.neueda.leap.kafka;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.TradeNotificationService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class TradeNotificationConsumerTest {

    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TradeNotificationService notifications = mock(TradeNotificationService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final TradeNotificationConsumer consumer =
            new TradeNotificationConsumer(mapper, processed, users, notifications, events);

    private static TradeExecutedEvent trade() {
        return new TradeExecutedEvent(UUID.fromString("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0001"),
                TradeExecutedEvent.TYPE, TradeExecutedEvent.SCHEMA_VERSION, 7L, 8L, 42L, 42L, "AAPL",
                TradeExecutedEvent.TradeType.BUY, new BigDecimal("2"), new BigDecimal("100"),
                new BigDecimal("200"), "USD", Instant.parse("2026-12-03T15:00:01Z"), "c-1");
    }

    @Test
    void persistsSuccessfulTradeAndPublishesForAfterCommitDelivery() throws Exception {
        when(processed.firstTime(Topics.GROUP_TRADE_NOTIFICATIONS, trade().eventId().toString())).thenReturn(true);
        when(users.findById(42L)).thenReturn(Optional.of(new User("alice", "alice@example.test", "hash")));
        TradeNotificationService.Notification notification = new TradeNotificationService.Notification(
                1L, trade().eventId(), 7L, 8L, "Purchase successful", "Bought shares.", "AAPL", "Apple Inc.", "BUY",
                trade().quantity(), trade().executionPrice(), trade().totalAmount(), "USD",
                trade().executionTimestamp(), null);
        when(notifications.persist(42L, trade())).thenReturn(notification);

        consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0L, "42",
                mapper.writeValueAsString(trade())));

        verify(notifications).persist(42L, trade());
        verify(events).publishEvent(new TradeNotificationConsumer.NotificationCreated("alice", notification));
    }

    @Test
    void ignoresDuplicateEvents() throws Exception {
        when(processed.firstTime(eq(Topics.GROUP_TRADE_NOTIFICATIONS), any())).thenReturn(false);

        consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0L, "42",
                mapper.writeValueAsString(trade())));

        verify(notifications, never()).persist(any(), any());
        verify(events, never()).publishEvent(any());
    }
}
