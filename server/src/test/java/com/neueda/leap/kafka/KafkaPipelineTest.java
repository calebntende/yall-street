package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PriceAlertRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.IntradayAccountValueService;
import com.neueda.leap.ws.OrderEventPublisher.OrderUpdate;
import com.neueda.leap.ws.PriceStreamer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/** Runs the real relay, listeners, retry and dead-letter handling against an embedded broker; only the database is mocked. */
@SpringJUnitConfig(KafkaPipelineTest.Config.class)
@EmbeddedKafka(partitions = 1, topics = {Topics.ORDERS_PLACED, Topics.ORDERS_FILLED, Topics.ORDERS_REJECTED,
        Topics.ORDERS_CANCELLED, Topics.TRADES_EXECUTED, Topics.ALERTS_TRIGGERED, Topics.PRICES_TICKS,
        Topics.TRADES_EXECUTED + Topics.DLT_SUFFIX})
class KafkaPipelineTest {

    @Configuration
    @EnableKafka
    static class Config {
        @Autowired EmbeddedKafkaBroker broker;

        @Bean ProducerFactoryHolder producerFactory() { return new ProducerFactoryHolder(broker); }

        @Bean KafkaTemplate<String, String> kafkaTemplate(ProducerFactoryHolder holder) {
            return new KafkaTemplate<>(holder.factory);
        }

        @Bean DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
            return new KafkaConfig().kafkaErrorHandler(template, new SimpleMeterRegistry());
        }

        @Bean ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(DefaultErrorHandler handler) {
            var props = KafkaTestUtils.consumerProps("pipeline-base", "false", broker);
            props.put("auto.offset.reset", "earliest");
            ConcurrentKafkaListenerContainerFactory<String, String> factory = new ConcurrentKafkaListenerContainerFactory<>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(props, new StringDeserializer(), new StringDeserializer()));
            factory.setCommonErrorHandler(handler);
            factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
            return factory;
        }

        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean ProcessedEvents processedEvents() { return mock(ProcessedEvents.class); }
        @Bean SimpMessagingTemplate messaging() { return mock(SimpMessagingTemplate.class); }
        @Bean JdbcTemplate jdbc() { return mock(JdbcTemplate.class); }
        @Bean PriceStreamer priceStreamer() { return mock(PriceStreamer.class); }
        @Bean IntradayAccountValueService snapshots() { return mock(IntradayAccountValueService.class); }
        @Bean PriceAlertRepository alerts() { return mock(PriceAlertRepository.class); }
        @Bean UserRepository users() { return mock(UserRepository.class); }
        @Bean OutboxService outbox() { return mock(OutboxService.class); }

        @Bean OrderNotificationConsumer notificationConsumer(ObjectMapper m, ProcessedEvents p, SimpMessagingTemplate s,
                UserRepository u) {
            return new OrderNotificationConsumer(m, p, s, u);
        }
        @Bean AdminTradeActivityConsumer adminTradeActivityConsumer(
                ObjectMapper m, ProcessedEvents p, SimpMessagingTemplate s) {
            return new AdminTradeActivityConsumer(m, p, s);
        }
        @Bean AuditConsumer auditConsumer(ObjectMapper m, JdbcTemplate j) { return new AuditConsumer(m, j); }
        @Bean AccountSnapshotConsumer snapshotConsumer(ObjectMapper m, ProcessedEvents p, IntradayAccountValueService s) {
            return new AccountSnapshotConsumer(m, p, s);
        }
        @Bean PriceTickConsumer tickConsumer(ObjectMapper m, PriceStreamer s) { return new PriceTickConsumer(m, s); }
        @Bean PriceAlertConsumer alertConsumer(ObjectMapper m, PriceAlertRepository a, UserRepository u, OutboxService o) {
            return new PriceAlertConsumer(m, a, u, o);
        }
        @Bean AlertNotificationConsumer alertNotificationConsumer(ObjectMapper m, ProcessedEvents p, SimpMessagingTemplate s) {
            return new AlertNotificationConsumer(m, p, s);
        }
    }

    static final class ProducerFactoryHolder {
        final DefaultKafkaProducerFactory<String, String> factory;

        ProducerFactoryHolder(EmbeddedKafkaBroker broker) {
            factory = new DefaultKafkaProducerFactory<>(KafkaTestUtils.producerProps(broker), new StringSerializer(),
                    new StringSerializer());
        }
    }

    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired EmbeddedKafkaBroker broker;
    @Autowired KafkaListenerEndpointRegistry registry;
    @Autowired ObjectMapper mapper;
    @Autowired ProcessedEvents processed;
    @Autowired SimpMessagingTemplate messaging;
    @Autowired JdbcTemplate jdbc;
    @Autowired PriceStreamer streamer;
    @Autowired UserRepository users;

    @BeforeEach
    void waitForListeners() {
        for (MessageListenerContainer container : registry.getListenerContainers()) {
            ContainerTestUtils.waitForAssignment(container, container.getContainerProperties().getTopics().length);
        }
    }

    private String tradeJson(String eventId, String username) throws Exception {
        when(users.findById(42L)).thenReturn(Optional.of(new User(username, username + "@example.test", "hash")));
        return mapper.writeValueAsString(new TradeExecutedEvent(UUID.fromString(eventId), TradeExecutedEvent.TYPE,
                TradeExecutedEvent.SCHEMA_VERSION, 7L, 8L, 42L, 42L, "AAPL", TradeExecutedEvent.TradeType.BUY,
                new BigDecimal("2"), new BigDecimal("100.0000"), new BigDecimal("200.0000"), "USD",
                Instant.parse("2026-12-03T15:00:01Z"), "c-" + username));
    }

    @Test
    void outboxRowIsRelayedThroughKafkaAndPushedToTheUser() throws Exception {
        String id = UUID.randomUUID().toString();
        when(processed.firstTime(Topics.GROUP_NOTIFICATIONS, id)).thenReturn(true);
        OutboxRelay relay = spy(new OutboxRelay(jdbc, kafka, 100, 7));
        doReturn(List.of(new OutboxRelay.Row(11L, UUID.fromString(id), Topics.TRADES_EXECUTED, "42",
                TradeExecutedEvent.TYPE, tradeJson(id, "relayuser")))).when(relay).fetchPending();

        relay.relay();

        verify(jdbc).update(contains("sent_at = now()"), eq(11L));
        verify(messaging, timeout(20_000)).convertAndSendToUser(eq("relayuser"), eq("/queue/orders"), any(OrderUpdate.class));
    }

    @Test
    void redeliveredEventIsPushedOnlyOnce() throws Exception {
        String id = UUID.randomUUID().toString();
        when(processed.firstTime(Topics.GROUP_NOTIFICATIONS, id)).thenReturn(true, false);
        String json = tradeJson(id, "dupuser");

        kafka.send(Topics.TRADES_EXECUTED, "42", json).get();
        kafka.send(Topics.TRADES_EXECUTED, "42", json).get();

        verify(processed, timeout(20_000).times(2)).firstTime(Topics.GROUP_NOTIFICATIONS, id);
        verify(messaging, times(1)).convertAndSendToUser(eq("dupuser"), eq("/queue/orders"), any(OrderUpdate.class));
    }

    @Test
    void poisonMessageIsDeadLetteredAndTheNextMessageStillProcesses() throws Exception {
        String id = UUID.randomUUID().toString();
        when(processed.firstTime(Topics.GROUP_NOTIFICATIONS, id)).thenReturn(true);

        kafka.send(Topics.TRADES_EXECUTED, "42", "not json at all").get();
        kafka.send(Topics.TRADES_EXECUTED, "42", tradeJson(id, "afterpoison")).get();

        verify(messaging, timeout(20_000)).convertAndSendToUser(eq("afterpoison"), eq("/queue/orders"), any(OrderUpdate.class));
        List<ConsumerRecord<String, String>> dead = readDeadLetters("not json at all");
        assertTrue(!dead.isEmpty(), "poison record should reach trades.executed.dlt");
        assertNotNull(dead.get(0).headers().lastHeader("kafka_dlt-original-topic"));
        assertEquals(Topics.TRADES_EXECUTED,
                new String(dead.get(0).headers().lastHeader("kafka_dlt-original-topic").value()));
    }

    private List<ConsumerRecord<String, String>> readDeadLetters(String payload) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps("dlt-reader-" + UUID.randomUUID(), "true", broker),
                new StringDeserializer(), new StringDeserializer()).createConsumer();
        try {
            broker.consumeFromAnEmbeddedTopic(consumer, Topics.TRADES_EXECUTED + Topics.DLT_SUFFIX);
            long deadline = System.currentTimeMillis() + 20_000;
            while (found.isEmpty() && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1));
                records.forEach(r -> { if (payload.equals(r.value())) found.add(r); });
            }
        } finally {
            consumer.close();
        }
        return found;
    }

    @Test
    void everyOrderEventIsWrittenToTheAuditLog() throws Exception {
        String id = UUID.randomUUID().toString();
        kafka.send(Topics.TRADES_EXECUTED, "42", tradeJson(id, "audituser")).get();

        verify(jdbc, timeout(20_000)).update(eq(AuditConsumer.INSERT), eq(UUID.fromString(id)),
                eq(Topics.TRADES_EXECUTED), eq("42"), eq(TradeExecutedEvent.TYPE), any(), any(), any(), any());
    }

    @Test
    void tradeActivityIsDeliveredToTheIndependentAdminConsumerGroup() throws Exception {
        String id = UUID.randomUUID().toString();
        when(processed.firstTime(Topics.GROUP_ADMIN_TRADING, id)).thenReturn(true);
        kafka.send(Topics.TRADES_EXECUTED, "42", tradeJson(id, "adminfeed")).get();

        verify(messaging, timeout(20_000)).convertAndSend(eq("/topic/admin/trades"), any(TradeExecutedEvent.class));
    }

    @Test
    void priceTickReachesThePriceStreamer() throws Exception {
        kafka.send(Topics.PRICES_TICKS, "ZZZZ", mapper.writeValueAsString(
                new PriceTickEvent("ZZZZ", new BigDecimal("12.34"), "2026-12-03T15:00:00Z"))).get();

        verify(streamer, timeout(20_000)).publish("ZZZZ", new BigDecimal("12.34"));
    }
}
