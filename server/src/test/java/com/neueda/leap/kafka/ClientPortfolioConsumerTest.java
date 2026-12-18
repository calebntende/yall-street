package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.controller.HomeController;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class ClientPortfolioConsumerTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final UserRepository users = mock(UserRepository.class);
    private final PortfolioPositionRepository positions = mock(PortfolioPositionRepository.class);
    private final HomeController home = mock(HomeController.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final ClientPortfolioConsumer consumer = new ClientPortfolioConsumer(
            mapper, processed, users, positions, home, messaging);

    @Test
    void sendsCurrentAccountAndFullHoldingsToTheAuthenticatedUserQueue() throws Exception {
        TradeExecutedEvent event = tradeEvent();
        when(processed.firstTime(Topics.GROUP_PORTFOLIO, event.eventId().toString())).thenReturn(true);
        when(users.findById(42L)).thenReturn(Optional.of(new User("alice", "alice@example.test", "hash")));
        when(positions.findAllByUserId(42L)).thenReturn(List.of());

        consumer.onTradeExecuted(record(event));

        ArgumentCaptor<ClientPortfolioConsumer.PortfolioSnapshot> snapshot =
                ArgumentCaptor.forClass(ClientPortfolioConsumer.PortfolioSnapshot.class);
        verify(messaging).convertAndSendToUser(eq("alice"), eq("/queue/portfolio"), snapshot.capture());
        assertEquals(event.eventId(), snapshot.getValue().eventId());
        assertEquals(42L, snapshot.getValue().accountId());
        assertEquals(List.of(), snapshot.getValue().positions());
        verify(home).homeFor(any(User.class), eq(false));
    }

    @Test
    void duplicateEventsDoNotSendAnotherSnapshot() throws Exception {
        TradeExecutedEvent event = tradeEvent();
        when(processed.firstTime(Topics.GROUP_PORTFOLIO, event.eventId().toString())).thenReturn(false);

        consumer.onTradeExecuted(record(event));

        verify(messaging, never()).convertAndSendToUser(any(), any(), any());
        verify(home, never()).homeFor(any(), anyBoolean());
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
