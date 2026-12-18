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
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class TradeInsightsConsumerTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final TradeInsightGenerator generator = mock(TradeInsightGenerator.class);
    private final UserRepository users = mock(UserRepository.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final TradeInsightsConsumer consumer =
            new TradeInsightsConsumer(mapper, processed, generator, users, messaging);

    @Test
    void sendsPersonalizedInsightToTheOwningUserQueue() throws Exception {
        TradeExecutedEvent event = tradeEvent();
        when(processed.firstTime(Topics.GROUP_INSIGHTS, event.eventId().toString())).thenReturn(true);
        when(users.findById(42L)).thenReturn(Optional.of(new User("alice", "alice@example.test", "hash")));
        when(generator.generate(event)).thenReturn("Your AAPL purchase is complete.");

        consumer.onTradeExecuted(record(event));

        ArgumentCaptor<TradeInsightsConsumer.TradeInsight> insight =
                ArgumentCaptor.forClass(TradeInsightsConsumer.TradeInsight.class);
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/insights"), insight.capture());
        org.junit.jupiter.api.Assertions.assertEquals(event.eventId(), insight.getValue().eventId());
        org.junit.jupiter.api.Assertions.assertEquals("Your AAPL purchase is complete.", insight.getValue().message());
    }

    @Test
    void duplicateEventsDoNotGenerateOrSendAnotherMessage() throws Exception {
        TradeExecutedEvent event = tradeEvent();
        when(processed.firstTime(Topics.GROUP_INSIGHTS, event.eventId().toString())).thenReturn(false);

        consumer.onTradeExecuted(record(event));

        verify(generator, never()).generate(any());
        verify(messaging, never()).convertAndSendToUser(any(), any(), any());
    }

    private ConsumerRecord<String, String> record(TradeExecutedEvent event) throws Exception {
        return new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0L, "42", mapper.writeValueAsString(event));
    }

    private static TradeExecutedEvent tradeEvent() {
        return new TradeExecutedEvent(UUID.randomUUID(), TradeExecutedEvent.TYPE, TradeExecutedEvent.SCHEMA_VERSION,
                1L, 2L, 42L, 42L, "AAPL", TradeExecutedEvent.TradeType.BUY,
                BigDecimal.ONE, new BigDecimal("100"), new BigDecimal("100"), "USD",
                Instant.parse("2026-12-01T10:00:00Z"), "c-1");
    }
}
