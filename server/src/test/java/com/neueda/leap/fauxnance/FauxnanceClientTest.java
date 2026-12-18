package com.neueda.leap.fauxnance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.neueda.leap.fauxnance.FauxnanceException.Kind;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FauxnanceClientTest {

    private static final String QUOTE = "{\"data\":{\"symbol\":\"AAPL\",\"price\":358.233,\"currency\":\"USD\","
            + "\"change\":2.653,\"changePercent\":0.7461,\"previousClose\":355.58,\"asOf\":\"2026-11-27T16:52:40Z\","
            + "\"marketState\":\"unknown\",\"extra\":1},\"meta\":{}}";
    private static final String BATCH = "{\"data\":{\"quotes\":[{\"symbol\":\"AAPL\",\"source\":\"cache\",\"stale\":false,"
            + "\"quote\":{\"symbol\":\"AAPL\",\"price\":358.2,\"asOf\":\"2026-11-27T16:52:40Z\"}},"
            + "{\"symbol\":\"NOPE\",\"error\":{\"code\":\"SYMBOL_NOT_FOUND\",\"message\":\"x\"}}]}}";

    private HttpServer server;
    private final List<String> keys = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger status = new AtomicInteger(200);
    private volatile String body = QUOTE;
    private volatile long delayMillis;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            keys.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Api-Key")));
            try {
                if (delayMillis > 0) Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private FauxnanceClient client(String key, Duration timeout) {
        FauxnanceProperties properties = new FauxnanceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setApiKey(key);
        properties.setRequestTimeout(timeout);
        return new FauxnanceClient(properties);
    }

    @Test
    void parsesA200QuoteAndIgnoresUnknownFields() {
        var quote = client("secret", Duration.ofSeconds(2)).quote("AAPL");
        assertEquals("AAPL", quote.symbol());
        assertEquals(0, quote.price().compareTo(new java.math.BigDecimal("358.233")));
        assertEquals(java.time.Instant.parse("2026-11-27T16:52:40Z"), quote.asOf());
    }

    @Test
    void sendsTheApiKeyHeader() {
        client("secret", Duration.ofSeconds(2)).quote("AAPL");
        assertEquals(List.of("secret"), keys);
    }

    @Test
    void healthIsCalledWithoutTheKey() {
        body = "{\"data\":{\"status\":\"degraded\",\"markets\":[{\"market\":\"US\",\"latestEod\":\"2026-11-25\",\"stale\":true}]}}";
        var health = client("secret", Duration.ofSeconds(2)).health();
        assertEquals("degraded", health.status());
        assertEquals(List.of("null"), keys);
    }

    @Test
    void parsesBatchItemsWithQuotesAndErrors() {
        body = BATCH;
        var batch = client("secret", Duration.ofSeconds(2)).quotes(List.of("AAPL", "NOPE"));
        assertEquals(2, batch.quotes().size());
        assertEquals("AAPL", batch.quotes().get(0).quote().symbol());
        assertNull(batch.quotes().get(1).quote());
        assertEquals("SYMBOL_NOT_FOUND", batch.quotes().get(1).error().code());
    }

    @Test
    void refusesBatchesOverTwentyFiveSymbolsWithoutCalling() {
        List<String> tooMany = IntStream.range(0, 26).mapToObj(i -> "S" + i).toList();
        assertThrows(IllegalArgumentException.class, () -> client("secret", Duration.ofSeconds(2)).quotes(tooMany));
        assertTrue(keys.isEmpty());
    }

    @Test
    void mapsHttpFailuresToKinds() {
        FauxnanceClient client = client("secret", Duration.ofSeconds(2));
        body = "{}";
        for (Object[] row : new Object[][] {
                {401, Kind.UNAUTHORIZED}, {403, Kind.UNAUTHORIZED}, {404, Kind.NOT_FOUND}, {429, Kind.RATE_LIMITED},
                {500, Kind.UPSTREAM}, {503, Kind.UPSTREAM}, {202, Kind.BACKFILL_IN_PROGRESS}, {400, Kind.BAD_REQUEST}}) {
            status.set((Integer) row[0]);
            FauxnanceException e = assertThrows(FauxnanceException.class, () -> client.quote("AAPL"));
            assertEquals(row[1], e.kind(), "HTTP " + row[0]);
            assertEquals(row[0], e.status());
        }
    }

    @Test
    void timesOutWhenTheServerIsSlow() {
        delayMillis = 1500;
        FauxnanceException e = assertThrows(FauxnanceException.class,
                () -> client("secret", Duration.ofMillis(200)).quote("AAPL"));
        assertEquals(Kind.TIMEOUT, e.kind());
    }

    @Test
    void reportsAnUnreadableBody() {
        body = "not json";
        FauxnanceException e = assertThrows(FauxnanceException.class,
                () -> client("secret", Duration.ofSeconds(2)).quote("AAPL"));
        assertEquals(Kind.BAD_RESPONSE, e.kind());
    }

    @Test
    void doesNotCallTheApiWhenNoKeyIsConfigured() {
        FauxnanceException e = assertThrows(FauxnanceException.class,
                () -> client("", Duration.ofSeconds(2)).quote("AAPL"));
        assertEquals(Kind.UNAUTHORIZED, e.kind());
        assertTrue(keys.isEmpty());
    }
}
