package com.neueda.leap.fauxnance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.neueda.leap.fauxnance.FauxnanceException.Kind;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchQuotes;
import com.neueda.leap.fauxnance.FauxnanceModels.Candles;
import com.neueda.leap.fauxnance.FauxnanceModels.Envelope;
import com.neueda.leap.fauxnance.FauxnanceModels.Health;
import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import com.neueda.leap.fauxnance.FauxnanceModels.SymbolInfo;
import com.neueda.leap.fauxnance.FauxnanceModels.Usage;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;

/** Thin HTTP client for the Fauxnance API. It never touches the quota counter; callers go through {@link ApiBudget}. */
@Component
public class FauxnanceClient {

    private static final String API_KEY_HEADER = "X-Api-Key";

    private final FauxnanceProperties properties;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public FauxnanceClient(FauxnanceProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder().connectTimeout(properties.getRequestTimeout()).build();
    }

    public boolean configured() {
        return properties.getApiKey() != null && !properties.getApiKey().isBlank();
    }

    /** Liveness is unauthenticated and free. */
    public Health health() {
        return get("/health", false, new TypeReference<Envelope<Health>>() {}).data();
    }

    public Usage usage() {
        return get("/usage", true, new TypeReference<Envelope<Usage>>() {}).data();
    }

    public Quote quote(String symbol) {
        return get("/quotes/" + encode(symbol), true, new TypeReference<Envelope<Quote>>() {}).data();
    }

    public BatchQuotes quotes(List<String> symbols) {
        if (symbols.isEmpty() || symbols.size() > properties.getBatchSize()) {
            throw new IllegalArgumentException("A batch must contain 1-" + properties.getBatchSize() + " symbols.");
        }
        return get("/quotes?symbols=" + encode(String.join(",", symbols)), true,
                new TypeReference<Envelope<BatchQuotes>>() {}).data();
    }

    public SymbolInfo symbol(String symbol) {
        return get("/symbols/" + encode(symbol), true, new TypeReference<Envelope<SymbolInfo>>() {}).data();
    }

    public Candles candles(String symbol, LocalDate from, LocalDate to) {
        return get("/candles/" + encode(symbol) + "?from=" + from + "&to=" + to, true,
                new TypeReference<Envelope<Candles>>() {}).data();
    }

    private <T> T get(String path, boolean authenticated, TypeReference<T> type) {
        if (authenticated && !configured()) {
            throw new FauxnanceException(Kind.UNAUTHORIZED, 0, "FAUXNANCE_API_KEY is not set.");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(properties.getBaseUrl() + path))
                .timeout(properties.getRequestTimeout())
                .header("Accept", "application/json")
                .GET();
        if (authenticated) request.header(API_KEY_HEADER, properties.getApiKey());

        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new FauxnanceException(Kind.TIMEOUT, 0, "Fauxnance did not answer in time.", e);
        } catch (IOException e) {
            throw new FauxnanceException(Kind.UPSTREAM, 0, "Fauxnance is unreachable.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FauxnanceException(Kind.UPSTREAM, 0, "Interrupted while calling Fauxnance.", e);
        }
        return parse(response, type);
    }

    private <T> T parse(HttpResponse<String> response, TypeReference<T> type) {
        int status = response.statusCode();
        if (status == 200) {
            try {
                return mapper.readValue(response.body(), type);
            } catch (IOException e) {
                throw new FauxnanceException(Kind.BAD_RESPONSE, status, "Unreadable Fauxnance response.", e);
            }
        }
        Kind kind = switch (status) {
            case 202 -> Kind.BACKFILL_IN_PROGRESS;
            case 400 -> Kind.BAD_REQUEST;
            case 401, 403 -> Kind.UNAUTHORIZED;
            case 404 -> Kind.NOT_FOUND;
            case 429 -> Kind.RATE_LIMITED;
            default -> Kind.UPSTREAM;
        };
        throw new FauxnanceException(kind, status, "Fauxnance answered HTTP " + status + ".");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
