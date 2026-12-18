package com.neueda.leap.fauxnance;

import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.FauxnanceModels.Candle;
import com.neueda.leap.service.MarketDataProvider;
import com.neueda.leap.service.MarketHoursService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Daily-candle history from Fauxnance: one request per symbol per day, shared by every range. */
@Service
public class FauxnanceMarketDataProvider implements MarketDataProvider {

    private static final Logger log = LoggerFactory.getLogger(FauxnanceMarketDataProvider.class);
    private static final int MAX_POINTS = 600;
    private static final long RETRY_AFTER_FAILURE_SECONDS = 300;
    private static final ZoneId ZONE = MarketHoursService.MARKET_ZONE;

    private record Cached(LocalDate day, List<Candle> candles) {}
    private record CachedFundamentals(LocalDate day, Optional<StockFundamentals> fundamentals) {}

    private final FauxnanceClient client;
    private final YahooFinanceClient yahooClient;
    private final ApiBudget budget;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<List<Candle>>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Instant> retryAt = new ConcurrentHashMap<>();
    private final Map<String, CachedFundamentals> fundamentalsCache = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Optional<StockFundamentals>>> fundamentalsInFlight = new ConcurrentHashMap<>();
    private final Map<String, Instant> fundamentalsRetryAt = new ConcurrentHashMap<>();

    public FauxnanceMarketDataProvider(
            FauxnanceClient client, YahooFinanceClient yahooClient, ApiBudget budget, Clock clock) {
        this.client = client;
        this.yahooClient = yahooClient;
        this.budget = budget;
        this.clock = clock;
    }

    @Override
    public Optional<StockFundamentals> fundamentals(String symbol) {
        LocalDate today = today();
        CachedFundamentals cached = fundamentalsCache.get(symbol);
        if (cached != null && cached.day().equals(today)) return cached.fundamentals();
        Optional<StockFundamentals> stale = cached == null ? Optional.empty() : cached.fundamentals();
        if (fundamentalsRetryAt.getOrDefault(symbol, Instant.EPOCH).isAfter(clock.instant())) return stale;

        CompletableFuture<Optional<StockFundamentals>> mine = new CompletableFuture<>();
        CompletableFuture<Optional<StockFundamentals>> existing = fundamentalsInFlight.putIfAbsent(symbol, mine);
        if (existing != null) return existing.join();
        Optional<StockFundamentals> result = stale;
        try {
            result = Optional.of(yahooClient.fundamentals(symbol));
            fundamentalsCache.put(symbol, new CachedFundamentals(today, result));
            fundamentalsRetryAt.remove(symbol);
        } catch (YahooFinanceClient.YahooFinanceException e) {
            log.warn("Yahoo Finance fundamentals for {} failed; using cached data.", symbol, e);
            fundamentalsRetryAt.put(symbol, clock.instant().plusSeconds(RETRY_AFTER_FAILURE_SECONDS));
        } finally {
            mine.complete(result);
            fundamentalsInFlight.remove(symbol, mine);
        }
        return result;
    }

    /** Intraday (1D) comes from the tick log, not from here; other ranges slice the cached daily candles. */
    @Override
    public Optional<List<Point>> history(String symbol, String range) {
        if ("1D".equals(range)) return Optional.empty();
        List<Candle> candles = candles(symbol);
        if (candles.isEmpty()) return Optional.empty();
        LocalDate today = today();
        LocalDate cutoff = cutoff(range, today);
        // Today's candle is still forming; the live quote stands in for it.
        List<Point> points = candles.stream()
                .filter(candle -> LocalDate.parse(candle.date()).isBefore(today))
                .filter(candle -> cutoff == null || !LocalDate.parse(candle.date()).isBefore(cutoff))
                .map(FauxnanceMarketDataProvider::point)
                .toList();
        return Optional.of(reduce(points));
    }

    List<Candle> candles(String symbol) {
        LocalDate today = today();
        Cached cached = cache.get(symbol);
        if (cached != null && cached.day().equals(today)) return cached.candles();
        List<Candle> stale = cached == null ? List.of() : cached.candles();
        if (retryAt.getOrDefault(symbol, Instant.EPOCH).isAfter(clock.instant())) return stale;

        CompletableFuture<List<Candle>> mine = new CompletableFuture<>();
        CompletableFuture<List<Candle>> existing = inFlight.putIfAbsent(symbol, mine);
        if (existing != null) return existing.join();
        List<Candle> result = stale;
        try {
            result = fetch(symbol, today, stale);
        } finally {
            mine.complete(result);
            inFlight.remove(symbol, mine);
        }
        return result;
    }

    private List<Candle> fetch(String symbol, LocalDate today, List<Candle> stale) {
        if (!client.configured() || !budget.tryAcquire(Purpose.ON_DEMAND)) return stale;
        try {
            List<Candle> fresh = client.candles(symbol, today.minusDays(3650), today).candles();
            if (fresh == null) fresh = List.of();
            cache.put(symbol, new Cached(today, fresh));
            return fresh;
        } catch (FauxnanceException e) {
            log.warn("Fauxnance history for {} failed ({}); using cached data.", symbol, e.kind());
            retryAt.put(symbol, clock.instant().plusSeconds(RETRY_AFTER_FAILURE_SECONDS));
            if (e.kind() == FauxnanceException.Kind.UNAUTHORIZED) budget.markAuthFailed();
            if (e.kind() == FauxnanceException.Kind.RATE_LIMITED) budget.backOff(java.time.Duration.ofMinutes(1));
            return stale;
        }
    }

    private LocalDate today() {
        return ZonedDateTime.ofInstant(clock.instant(), ZONE).toLocalDate();
    }

    private static LocalDate cutoff(String range, LocalDate today) {
        return switch (range) {
            case "1W" -> today.minusDays(7);
            case "1M" -> today.minusDays(30);
            case "3M" -> today.minusDays(90);
            case "6M" -> today.minusDays(182);
            case "1Y" -> today.minusDays(365);
            case "5Y" -> today.minusDays(1825);
            case "10Y" -> today.minusDays(3650);
            default -> null;
        };
    }

    private static Point point(Candle candle) {
        ZonedDateTime close = LocalDate.parse(candle.date()).atTime(LocalTime.of(16, 0)).atZone(ZONE);
        BigDecimal value = candle.close() == null ? BigDecimal.ZERO : candle.close();
        return new Point(close.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), value);
    }

    private static List<Point> reduce(List<Point> points) {
        if (points.size() <= MAX_POINTS) return points;
        int stride = (int) Math.ceil((double) points.size() / MAX_POINTS);
        List<Point> reduced = new ArrayList<>();
        for (int i = points.size() - 1; i >= 0; i -= stride) reduced.add(0, points.get(i));
        return reduced;
    }
}
