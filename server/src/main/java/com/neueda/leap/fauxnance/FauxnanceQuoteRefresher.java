package com.neueda.leap.fauxnance;

import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchItem;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchQuotes;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.service.MarketHoursService;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/** Refreshes market_quotes from Fauxnance with one batch call (up to 25 symbols) per poll cycle. */
@Component
public class FauxnanceQuoteRefresher {

    private static final Logger log = LoggerFactory.getLogger(FauxnanceQuoteRefresher.class);
    private static final Duration RATE_LIMIT_BACKOFF = Duration.ofMinutes(1);

    private final FauxnanceClient client;
    private final FauxnanceProperties properties;
    private final ApiBudget budget;
    private final MarketQuoteRepository quotes;
    private final QuoteApplier applier;
    private final VisibleSymbols visible;
    private final TransactionOperations transaction;
    private final Clock clock;
    private LocalDate reconciledDay;

    public FauxnanceQuoteRefresher(FauxnanceClient client, FauxnanceProperties properties, ApiBudget budget,
            MarketQuoteRepository quotes, QuoteApplier applier, VisibleSymbols visible,
            TransactionOperations transaction, Clock clock) {
        this.client = client;
        this.properties = properties;
        this.budget = budget;
        this.quotes = quotes;
        this.applier = applier;
        this.visible = visible;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${fauxnance.poll-interval-seconds:30}", timeUnit = TimeUnit.SECONDS, initialDelay = 10)
    public void poll() {
        cycle(Purpose.POLL, false);
    }

    /** Fills quotes that have never come from Fauxnance, even when the market is closed (counted, one call). */
    @EventListener(ApplicationReadyEvent.class)
    public void fillMissingOnStartup() {
        cycle(Purpose.ON_DEMAND, true);
    }

    synchronized void cycle(Purpose purpose, boolean onlyNeverRefreshed) {
        if (!client.configured()) return;
        List<String> batch = nextBatch(onlyNeverRefreshed);
        if (batch.isEmpty()) return;
        if (!reconcileOncePerDay(purpose)) return;
        if (!budget.tryAcquire(purpose)) return;
        try {
            BatchQuotes result = client.quotes(batch);
            transaction.executeWithoutResult(status -> store(result));
        } catch (FauxnanceException e) {
            handle(e);
        }
    }

    private List<String> nextBatch(boolean onlyNeverRefreshed) {
        Set<String> priority = visible.recent();
        List<MarketQuote> candidates = new ArrayList<>(quotes.findAll());
        if (onlyNeverRefreshed) candidates.removeIf(quote -> quote.getSource().startsWith(MarketQuote.SOURCE_REAL));
        candidates.sort(Comparator
                .comparing((MarketQuote quote) -> !priority.contains(quote.getSymbol()))
                .thenComparing(MarketQuote::getPriceAsOf));
        return candidates.stream().limit(properties.getBatchSize()).map(MarketQuote::getSymbol).toList();
    }

    /** One /usage call per day keeps the local counter in step with the server's. */
    private boolean reconcileOncePerDay(Purpose purpose) {
        LocalDate today = ZonedDateTime.ofInstant(clock.instant(), MarketHoursService.MARKET_ZONE).toLocalDate();
        if (today.equals(reconciledDay)) return true;
        if (!budget.tryAcquire(purpose)) return false;
        try {
            budget.reconcile(client.usage().usedToday());
            reconciledDay = today;
            return true;
        } catch (FauxnanceException e) {
            handle(e);
            return false;
        }
    }

    private void store(BatchQuotes result) {
        if (result == null || result.quotes() == null) return;
        Map<String, MarketQuote> rows = quotes.findAllById(
                result.quotes().stream().map(BatchItem::symbol).toList()).stream()
                .collect(Collectors.toMap(MarketQuote::getSymbol, Function.identity()));
        for (BatchItem item : result.quotes()) {
            MarketQuote row = rows.get(item.symbol());
            if (row != null && item.quote() != null && item.quote().price() != null) applier.apply(row, item.quote());
        }
    }

    private void handle(FauxnanceException e) {
        switch (e.kind()) {
            case RATE_LIMITED -> budget.backOff(RATE_LIMIT_BACKOFF);
            case UNAUTHORIZED -> budget.markAuthFailed();
            default -> { }
        }
        log.warn("Fauxnance refresh failed ({}); keeping cached prices.", e.kind());
    }
}
