package com.neueda.leap.service;

import com.neueda.leap.fauxnance.ApiBudget;
import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.FauxnanceClient;
import com.neueda.leap.fauxnance.FauxnanceException;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchItem;
import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Single shared source for the US markets overview. Fauxnance serves stock/ETF quotes, so each index, bond, volatility,
 * gold and bitcoin line is shown through a liquid ETF proxy and labelled as such; values are never invented. One
 * batch call refreshes all of them, the result is cached, and every change is pushed to /topic/market.indices.
 */
@Service
public class MarketIndicesService {

    public static final String TOPIC = "/topic/market.indices";
    private static final Logger log = LoggerFactory.getLogger(MarketIndicesService.class);
    private static final Duration STALE_AFTER = Duration.ofMinutes(15);
    private static final Duration RETRY_AFTER = Duration.ofMinutes(1);

    private record Def(String symbol, String name, String proxy) {}

    private static final int INDEX_COUNT = 4;
    // The first INDEX_COUNT entries are the headline indices; the rest only appear in the ticker.
    private static final List<Def> INDICES = List.of(
            new Def("SPX", "S&P 500", "SPY"), new Def("DJI", "Dow 30", "DIA"),
            new Def("IXIC", "Nasdaq Composite", "QQQ"), new Def("RUT", "Russell 2000", "IWM"),
            new Def("US10Y", "10-Yr Bond", "IEF"), new Def("VIX", "VIX", "VIXY"),
            new Def("GOLD", "Gold", "GLD"), new Def("BTCUSD", "Bitcoin USD", "IBIT"));

    public record IndexQuote(String name, String symbol, String proxySymbol, boolean proxy, BigDecimal value,
            BigDecimal previousClose, BigDecimal change, BigDecimal changePercent, String status, boolean stale,
            String asOf) {}

    /** status: OPEN or CLOSED (exchange hours); each index is UNAVAILABLE when no price has ever been received. */
    public record Snapshot(String marketStatus, String source, List<IndexQuote> indices, List<IndexQuote> ticker,
            String updatedAt) {}

    private final FauxnanceClient client;
    private final ApiBudget budget;
    private final MarketHoursService marketHours;
    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private volatile Map<String, Quote> latest = Map.of();
    private volatile Instant lastAttempt = Instant.EPOCH;
    private volatile Instant lastSuccess;
    private volatile Snapshot lastPublished;

    public MarketIndicesService(FauxnanceClient client, ApiBudget budget, MarketHoursService marketHours,
            SimpMessagingTemplate messaging, Clock clock) {
        this.client = client;
        this.budget = budget;
        this.marketHours = marketHours;
        this.messaging = messaging;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void loadOnStartup() {
        refresh(Purpose.ON_DEMAND);
    }

    @Scheduled(fixedDelayString = "${market.indices.poll-seconds:60}", timeUnit = TimeUnit.SECONDS, initialDelay = 15)
    public void poll() {
        refresh(Purpose.POLL);
    }

    /** Cached snapshot; retries at most once a minute when nothing has been loaded yet. */
    public Snapshot snapshot() {
        if (latest.isEmpty() && Duration.between(lastAttempt, clock.instant()).compareTo(RETRY_AFTER) > 0) {
            refresh(Purpose.ON_DEMAND);
        }
        return build();
    }

    private synchronized void refresh(Purpose purpose) {
        if (!client.configured()) return;
        lastAttempt = clock.instant();
        if (!budget.tryAcquire(purpose)) return;
        try {
            Map<String, Quote> quotes = client.quotes(INDICES.stream().map(Def::proxy).toList()).quotes().stream()
                    .filter(item -> item.quote() != null && item.quote().price() != null)
                    .collect(Collectors.toMap(BatchItem::symbol, BatchItem::quote, (a, b) -> a));
            if (quotes.isEmpty()) return;
            // Merge so one missing symbol keeps its last known price (flagged stale) instead of disappearing.
            Map<String, Quote> merged = new java.util.HashMap<>(latest);
            merged.putAll(quotes);
            latest = Map.copyOf(merged);
            lastSuccess = clock.instant();
        } catch (FauxnanceException e) {
            switch (e.kind()) {
                case RATE_LIMITED -> budget.backOff(Duration.ofMinutes(1));
                case UNAUTHORIZED -> budget.markAuthFailed();
                default -> { }
            }
            log.warn("Market indices refresh failed ({}); serving cached values.", e.kind());
            return;
        }
        Snapshot next = build();
        if (!next.indices().equals(lastPublished == null ? null : lastPublished.indices())) {
            lastPublished = next;
            messaging.convertAndSend(TOPIC, next);
        }
    }

    private Snapshot build() {
        Instant now = clock.instant();
        boolean open = marketHours.isMarketOpenAt(ZonedDateTime.ofInstant(now, MarketHoursService.MARKET_ZONE));
        boolean fresh = lastSuccess != null && Duration.between(lastSuccess, now).compareTo(STALE_AFTER) <= 0;
        List<IndexQuote> list = INDICES.stream().map(def -> {
            Quote q = latest.get(def.proxy());
            if (q == null) {
                return new IndexQuote(def.name(), def.symbol(), def.proxy(), true, null, null, null, null,
                        "UNAVAILABLE", true, null);
            }
            return new IndexQuote(def.name(), def.symbol(), def.proxy(), true, q.price(), q.previousClose(),
                    q.change(), q.changePercent(), open ? "OPEN" : "CLOSED", open && !fresh,
                    q.asOf() == null ? null : q.asOf().toString());
        }).toList();
        return new Snapshot(open ? "OPEN" : "CLOSED",
                "Values are shown via ETF proxies (SPY, DIA, QQQ, IWM, IEF, VIXY, GLD, IBIT), not actual index, "
                        + "yield, spot or crypto levels.",
                list.subList(0, INDEX_COUNT), list, lastSuccess == null ? null : lastSuccess.toString());
    }
}
