package com.neueda.leap.fauxnance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neueda.leap.service.MarketDataProvider.StockFundamentals;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads delayed stock fundamentals from Yahoo Finance's quote-summary and chart endpoints. */
@Component
public class YahooFinanceClient {

    private static final Logger log = LoggerFactory.getLogger(YahooFinanceClient.class);
    private static final String USER_AGENT = "Mozilla/5.0 (compatible; LeapStockApp/1.0)";

    private final String baseUrl;
    private final String cookieUrl;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile String crumb;

    public YahooFinanceClient(
            @Value("${yahoo.finance.base-url:https://query1.finance.yahoo.com}") String baseUrl,
            @Value("${yahoo.finance.cookie-url:https://fc.yahoo.com}") String cookieUrl) {
        this.baseUrl = baseUrl;
        this.cookieUrl = cookieUrl;
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        this.http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public StockFundamentals fundamentals(String symbol) {
        JsonNode summary = getJson("/v10/finance/quoteSummary/" + encode(symbol)
                + "?modules=summaryDetail&crumb=" + encode(crumb()));
        JsonNode details = summary.path("quoteSummary").path("result").path(0).path("summaryDetail");
        if (details.isMissingNode() || details.isNull()) {
            throw new YahooFinanceException("Yahoo Finance returned no fundamentals for " + symbol + ".");
        }

        BigDecimal dividendYield = decimal(details, "dividendYield");
        if (dividendYield != null) dividendYield = dividendYield.movePointRight(2);
        BigDecimal quarterlyDividend = latestDividend(symbol);
        return new StockFundamentals(
                decimal(details, "marketCap"),
                decimal(details, "trailingPE"),
                decimal(details, "regularMarketVolume"),
                dividendYield,
                quarterlyDividend);
    }

    private BigDecimal latestDividend(String symbol) {
        try {
            JsonNode chart = getJson("/v8/finance/chart/" + encode(symbol)
                    + "?range=1y&interval=1d&events=div");
            JsonNode dividends = chart.path("chart").path("result").path(0).path("events").path("dividends");
            if (!dividends.isObject()) return null;
            return java.util.stream.StreamSupport.stream(dividends.spliterator(), false)
                    .max(Comparator.comparingLong(event -> event.path("date").asLong()))
                    .map(event -> decimal(event, "amount"))
                    .orElse(null);
        } catch (YahooFinanceException e) {
            log.warn("Yahoo Finance dividend history for {} failed; other fundamentals remain available.", symbol, e);
            return null;
        }
    }

    private JsonNode getJson(String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<String> response = send(request, "Yahoo Finance");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new YahooFinanceException("Yahoo Finance answered HTTP " + response.statusCode() + ".");
        }
        try {
            JsonNode json = mapper.readTree(response.body());
            JsonNode error = json.path("chart").path("error");
            if (!error.isMissingNode() && !error.isNull()) {
                throw new YahooFinanceException("Yahoo Finance rejected the chart request: " + error.path("description").asText());
            }
            JsonNode summaryError = json.path("quoteSummary").path("error");
            if (!summaryError.isMissingNode() && !summaryError.isNull()) {
                throw new YahooFinanceException("Yahoo Finance rejected the fundamentals request: "
                        + summaryError.path("description").asText());
            }
            return json;
        } catch (IOException e) {
            throw new YahooFinanceException("Yahoo Finance returned invalid JSON.", e);
        }
    }

    private String crumb() {
        String current = crumb;
        if (current != null) return current;
        synchronized (this) {
            if (crumb != null) return crumb;
            HttpRequest bootstrap = HttpRequest.newBuilder(URI.create(cookieUrl))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            send(bootstrap, "Yahoo Finance cookie bootstrap");
            HttpRequest crumbRequest = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/test/getcrumb"))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            HttpResponse<String> response = send(crumbRequest, "Yahoo Finance crumb");
            if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body().isBlank()) {
                throw new YahooFinanceException("Yahoo Finance did not provide an API crumb.");
            }
            crumb = response.body().trim();
            return crumb;
        }
    }

    private HttpResponse<String> send(HttpRequest request, String service) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new YahooFinanceException(service + " is unreachable.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new YahooFinanceException("Interrupted while contacting " + service + ".", e);
        }
    }

    private static BigDecimal decimal(JsonNode parent, String field) {
        JsonNode raw = parent.path(field).path("raw");
        if (raw.isNumber()) return raw.decimalValue();
        JsonNode direct = parent.path(field);
        return direct.isNumber() ? direct.decimalValue() : null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static final class YahooFinanceException extends RuntimeException {
        YahooFinanceException(String message) {
            super(message);
        }

        YahooFinanceException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
