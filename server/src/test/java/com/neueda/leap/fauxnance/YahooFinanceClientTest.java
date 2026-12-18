package com.neueda.leap.fauxnance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.neueda.leap.service.MarketDataProvider.StockFundamentals;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class YahooFinanceClientTest {

    private HttpServer server;
    private YahooFinanceClient client;
    private final AtomicBoolean crumbRequestHadCookie = new AtomicBoolean();
    private final AtomicBoolean summaryRequestHadCrumb = new AtomicBoolean();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/seed", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "session=valid; Path=/");
            respond(exchange, 200, "");
        });
        server.createContext("/v1/test/getcrumb", exchange -> {
            crumbRequestHadCookie.set(exchange.getRequestHeaders().getFirst("Cookie") != null);
            respond(exchange, 200, "test-crumb");
        });
        server.createContext("/v10/finance/quoteSummary/AAPL", exchange -> {
            summaryRequestHadCrumb.set(exchange.getRequestURI().getRawQuery().contains("crumb=test-crumb"));
            respond(exchange, 200, """
                    {"quoteSummary":{"result":[{"summaryDetail":{
                      "marketCap":{"raw":1234567890},
                      "trailingPE":{"raw":21.5},
                      "regularMarketVolume":{"raw":7654321},
                      "dividendYield":{"raw":0.005}
                    }}],"error":null}}
                    """);
        });
        server.createContext("/v8/finance/chart/AAPL", exchange -> respond(exchange, 200, """
                {"chart":{"result":[{"events":{"dividends":{
                  "1780000000":{"date":1780000000,"amount":0.22},
                  "1790000000":{"date":1790000000,"amount":0.24}
                }}}],"error":null}}
                """));
        server.start();
        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        client = new YahooFinanceClient(baseUrl, baseUrl + "/seed");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void readsAndNormalizesYahooFundamentalsAndLatestDividend() {
        StockFundamentals fundamentals = client.fundamentals("AAPL");

        assertEquals(0, fundamentals.marketCap().compareTo(new java.math.BigDecimal("1234567890")));
        assertEquals(0, fundamentals.peRatio().compareTo(new java.math.BigDecimal("21.5")));
        assertEquals(0, fundamentals.volume().compareTo(new java.math.BigDecimal("7654321")));
        assertEquals(0, fundamentals.dividendYield().compareTo(new java.math.BigDecimal("0.5")));
        assertEquals(0, fundamentals.quarterlyDividend().compareTo(new java.math.BigDecimal("0.24")));
        assertTrue(crumbRequestHadCookie.get());
        assertTrue(summaryRequestHadCrumb.get());
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
