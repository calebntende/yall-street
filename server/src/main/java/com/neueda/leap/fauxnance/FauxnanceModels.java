package com.neueda.leap.fauxnance;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Payload shapes taken from real responses of https://api.fauxnance.neueda.com/v1 (see api-contract/fauxnance-openapi.yaml). */
public final class FauxnanceModels {

    private FauxnanceModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Envelope<T>(T data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Health(String status, List<MarketFreshness> markets) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MarketFreshness(String market, String latestEod, boolean stale) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Usage(String keyLabel, int dailyQuota, int usedToday, Instant resetsAt) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Quote(
            String symbol, BigDecimal price, String currency, BigDecimal change,
            BigDecimal changePercent, BigDecimal previousClose, Instant asOf, String marketState) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BatchQuotes(List<BatchItem> quotes) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BatchItem(String symbol, String source, boolean stale, Quote quote, ItemError error) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemError(String code, String message) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SymbolInfo(String symbol, String name, String type, String exchange, String currency, boolean active) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Candles(String symbol, String interval, String currency, List<Candle> candles) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Candle(String date, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            BigDecimal adjclose, BigDecimal volume, boolean synthetic) {}
}
