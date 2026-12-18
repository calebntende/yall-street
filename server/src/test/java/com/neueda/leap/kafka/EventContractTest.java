package com.neueda.leap.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Pins the wire format of the v1 events and the idempotent audit insert. */
class EventContractTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    private String golden(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/contracts/" + name)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test
    void orderFilledV1ReadsFromTheGoldenPayload() throws Exception {
        OrderEvent event = mapper.readValue(golden("order-filled-v1.json"), OrderEvent.class);

        assertEquals("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0001", event.eventId());
        assertEquals(OrderEvent.FILLED, event.eventType());
        assertEquals(1, event.schemaVersion());
        assertEquals(42L, event.userId());
        assertEquals("alice", event.username());
        assertEquals(new BigDecimal("200.0000"), event.totalAmount());
    }

    @Test
    void consumersTolerateFieldsAddedByALaterCompatibleVersion() throws Exception {
        String extended = golden("order-filled-v1.json").replaceFirst("\\{", "{\"newOptionalField\":\"x\",");

        OrderEvent event = mapper.readValue(extended, OrderEvent.class);

        assertEquals("AAPL", event.symbol());
    }

    @Test
    void serializedEventKeepsTheGoldenFieldNames() throws Exception {
        OrderEvent event = mapper.readValue(golden("order-filled-v1.json"), OrderEvent.class);

        var written = mapper.readTree(mapper.writeValueAsString(event));
        var golden = mapper.readTree(golden("order-filled-v1.json"));

        java.util.Set<String> writtenNames = new java.util.TreeSet<>();
        written.fieldNames().forEachRemaining(writtenNames::add);
        java.util.Set<String> goldenNames = new java.util.TreeSet<>();
        golden.fieldNames().forEachRemaining(goldenNames::add);
        assertEquals(goldenNames, writtenNames);
    }

    @Test
    void tradeExecutedEventRoundTripsWithItsVersionedFinancialFields() throws Exception {
        TradeExecutedEvent event = new TradeExecutedEvent(UUID.randomUUID(), TradeExecutedEvent.TYPE,
                TradeExecutedEvent.SCHEMA_VERSION, 7L, 8L, 42L, 42L, "AAPL", TradeExecutedEvent.TradeType.BUY,
                new BigDecimal("2"), new BigDecimal("100.0000"), new BigDecimal("200.0000"), "USD",
                Instant.parse("2026-12-03T15:00:01Z"), "client-order-1");

        TradeExecutedEvent decoded = mapper.readValue(mapper.writeValueAsBytes(event), TradeExecutedEvent.class);

        assertEquals(event, decoded);
    }

    @Test
    void auditInsertIsIdempotentByEventIdAndReplayCallsItAgainWithTheSameKey() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuditConsumer audit = new AuditConsumer(mapper, jdbc);
        ConsumerRecord<String, String> record = new ConsumerRecord<>(Topics.ORDERS_FILLED, 3, 17L, "42",
                golden("order-filled-v1.json"));

        audit.store(record);
        audit.store(record);

        assertTrue(AuditConsumer.INSERT.contains("ON CONFLICT (event_id) DO NOTHING"));
        verify(jdbc, times(2)).update(eq(AuditConsumer.INSERT), eq(UUID.fromString("0b4f6b9e-6a3a-4a52-9a53-0d4b1f0a0001")),
                eq(Topics.ORDERS_FILLED), eq("42"), eq("ORDER_FILLED"), eq(record.value()), any(Timestamp.class),
                anyInt(), anyLong());
    }
}
