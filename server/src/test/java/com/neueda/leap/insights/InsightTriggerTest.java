package com.neueda.leap.insights;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.neueda.leap.kafka.ProcessedEvents;
import com.neueda.leap.kafka.Topics;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.OrderService.OrderExecutedEvent;
import com.neueda.leap.service.OrderService.OrderResult;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

class InsightTriggerTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final InsightService insights = mock(InsightService.class);
    private final InsightKafkaConsumer consumer = new InsightKafkaConsumer(mapper, processed, insights);

    private static String event(UUID id, long userId, String executedAt) {
        return """
                {"eventId":"%s","eventType":"TRADE_EXECUTED","schemaVersion":1,"tradeId":1,"orderId":2,"accountId":%d,
                 "userId":%d,"stockSymbol":"AAPL","tradeType":"BUY","quantity":1,"executionPrice":10,"totalAmount":10,
                 "currency":"USD","executionTimestamp":"%s","correlationId":"c"}
                """.formatted(id, userId, userId, executedAt);
    }

    @Test
    void aTradeEventRefreshesTheTradersInsightsOnce() throws Exception {
        UUID id = UUID.randomUUID();
        when(processed.firstTime(Topics.GROUP_INSIGHT_REFRESH, id.toString())).thenReturn(true);

        consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0, "1", event(id, 7, "2026-06-01T12:00:00Z")));

        verify(insights).refresh(7L, Instant.parse("2026-06-01T12:00:00Z"), "TRADE_EVENT");
    }

    @Test
    void aRedeliveredEventIsIgnored() throws Exception {
        UUID id = UUID.randomUUID();
        when(processed.firstTime(Topics.GROUP_INSIGHT_REFRESH, id.toString())).thenReturn(false);

        consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0, "1", event(id, 7, "2026-06-01T12:00:00Z")));

        verify(insights, never()).refresh(anyLong(), any(), any());
    }

    @Test
    void aMalformedEventFailsSoItCanBeDeadLettered() {
        assertThrows(JsonProcessingException.class,
                () -> consumer.onTradeExecuted(new ConsumerRecord<>(Topics.TRADES_EXECUTED, 0, 0, "1", "{not json")));
        verify(insights, never()).refresh(anyLong(), any(), any());
    }

    @Test
    void localTriggerRefreshesForFilledOrdersOnly() {
        UserRepository users = mock(UserRepository.class);
        User user = mock(User.class);
        when(user.getId()).thenReturn(7L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        LocalInsightTrigger trigger = new LocalInsightTrigger(insights, users, mock(PlatformTransactionManager.class));

        trigger.onExecuted(new OrderExecutedEvent("alice", "c1", result("PENDING")));
        trigger.onExecuted(new OrderExecutedEvent("alice", "c2", result("FILLED")));

        verify(insights, timeout(2000)).refresh(eq(7L), any(), eq("LOCAL_ORDER"));
        verify(insights, org.mockito.Mockito.times(1)).refresh(anyLong(), any(), any());
        trigger.shutdown();
    }

    private static OrderResult result(String status) {
        OrderResult r = mock(OrderResult.class);
        when(r.status()).thenReturn(status);
        return r;
    }

    @Test
    void kafkaDisabledWiresTheLocalTriggerAndNoConsumer() {
        new ApplicationContextRunner()
                .withPropertyValues("app.kafka.enabled=false")
                .withBean(InsightService.class, () -> insights)
                .withBean(UserRepository.class, () -> mock(UserRepository.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(ProcessedEvents.class, () -> processed)
                .withUserConfiguration(LocalInsightTrigger.class, InsightKafkaConsumer.class)
                .run(ctx -> {
                    assertTrue(ctx.getBeansOfType(LocalInsightTrigger.class).size() == 1);
                    assertTrue(ctx.getBeansOfType(InsightKafkaConsumer.class).isEmpty());
                });
    }

    @Test
    void kafkaEnabledWiresTheConsumerAndNoLocalTrigger() {
        new ApplicationContextRunner()
                .withPropertyValues("app.kafka.enabled=true")
                .withBean(InsightService.class, () -> insights)
                .withBean(UserRepository.class, () -> mock(UserRepository.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(ProcessedEvents.class, () -> processed)
                .withUserConfiguration(LocalInsightTrigger.class, InsightKafkaConsumer.class)
                .run(ctx -> {
                    assertTrue(ctx.getBeansOfType(LocalInsightTrigger.class).isEmpty());
                    assertEquals(1, ctx.getBeansOfType(InsightKafkaConsumer.class).size());
                });
    }
}
