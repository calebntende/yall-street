package com.neueda.leap.fauxnance;

import static com.neueda.leap.fauxnance.TestSupport.et;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchItem;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchQuotes;
import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import com.neueda.leap.fauxnance.FauxnanceModels.Usage;
import com.neueda.leap.fauxnance.TestSupport.MemoryUsageStore;
import com.neueda.leap.fauxnance.TestSupport.MutableClock;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.service.MarketHoursService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionOperations;

class FauxnanceQuoteRefresherTest {

    private FauxnanceClient client;
    private MarketQuoteRepository repository;
    private VisibleSymbols visible;
    private MutableClock clock;
    private MemoryUsageStore store;
    private FauxnanceQuoteRefresher refresher;
    private final List<MarketQuote> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        clock = new MutableClock(et(2026, 11, 25, 10, 0));
        store = new MemoryUsageStore();
        client = mock(FauxnanceClient.class);
        repository = mock(MarketQuoteRepository.class);
        visible = new VisibleSymbols(clock);
        FauxnanceProperties properties = new FauxnanceProperties();
        ApiBudget budget = new ApiBudget(properties, store, new MarketHoursService(java.time.Clock.systemUTC()), clock);
        QuoteApplier applier = new QuoteApplier(new SyntheticTicker(), new TickLog());
        refresher = new FauxnanceQuoteRefresher(client, properties, budget, repository, applier, visible,
                TransactionOperations.withoutTransaction(), clock);

        when(client.configured()).thenReturn(true);
        when(client.usage()).thenReturn(new Usage("k", 2000, 5, Instant.parse("2026-11-28T00:00:00Z")));
        when(repository.findAll()).thenReturn(rows);
    }

    private MarketQuote row(String symbol, int minutesAgo) {
        MarketQuote quote = new MarketQuote(symbol);
        quote.applyRealQuote(BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO,
                LocalDateTime.of(2026, 11, 25, 9, 0).minusMinutes(minutesAgo), LocalDate.of(2026, 11, 25));
        return quote;
    }

    @Test
    void sendsAtMostTwentyFiveSymbolsInOneBatchCall() {
        IntStream.range(0, 40).forEach(i -> rows.add(row("S" + i, i)));
        when(client.quotes(anyList())).thenReturn(new BatchQuotes(List.of()));

        refresher.cycle(Purpose.POLL, false);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> batch = ArgumentCaptor.forClass(List.class);
        verify(client, times(1)).quotes(batch.capture());
        assertEquals(25, batch.getValue().size());
    }

    @Test
    void visibleSymbolsGoFirstThenTheStalestQuotes() {
        IntStream.range(0, 30).forEach(i -> rows.add(row("S" + i, 100 - i))); // S0 is the stalest
        visible.touch(Set.of("S29"));
        when(client.quotes(anyList())).thenReturn(new BatchQuotes(List.of()));

        refresher.cycle(Purpose.POLL, false);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> batch = ArgumentCaptor.forClass(List.class);
        verify(client).quotes(batch.capture());
        assertEquals("S29", batch.getValue().get(0));
        assertEquals("S0", batch.getValue().get(1));
    }

    @Test
    void makesNoCallsOutsideMarketHours() {
        rows.add(row("AAPL", 1));
        clock.set(et(2026, 11, 28, 11, 0)); // Saturday
        refresher.cycle(Purpose.POLL, false);
        verify(client, never()).quotes(anyList());
        verify(client, never()).usage();
    }

    @Test
    void reconcilesWithTheServerQuotaOncePerDay() {
        rows.add(row("AAPL", 1));
        when(client.quotes(anyList())).thenReturn(new BatchQuotes(List.of()));
        refresher.cycle(Purpose.POLL, false);
        refresher.cycle(Purpose.POLL, false);
        verify(client, times(1)).usage();
        verify(client, times(2)).quotes(anyList());
        // 1 usage + 2 quotes made locally; the server said 5 were already used, so the counter was raised first.
        assertEquals(7, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void storesTheRealQuoteAndKeepsFillsOnTheRealPrice() {
        MarketQuote aapl = row("AAPL", 1);
        rows.add(aapl);
        when(repository.findAllById(anyList())).thenReturn(List.of(aapl));
        Quote quote = new Quote("AAPL", new BigDecimal("358.233"), "USD", new BigDecimal("2.653"),
                new BigDecimal("0.7461"), new BigDecimal("355.58"), Instant.parse("2026-11-25T15:00:00Z"), "open");
        when(client.quotes(anyList())).thenReturn(new BatchQuotes(List.of(
                new BatchItem("AAPL", "cache", false, quote, null))));

        refresher.cycle(Purpose.POLL, false);

        assertEquals(0, aapl.getCurrentPrice().compareTo(new BigDecimal("358.233")));
        assertEquals(0, aapl.getSessionOpenPrice().compareTo(new BigDecimal("355.58")));
        assertEquals(MarketQuote.SOURCE_REAL, aapl.getSource());
        assertEquals(0, aapl.getTradablePrice().compareTo(new BigDecimal("358.233")));
    }

    @Test
    void keepsCachedPricesWhenTheApiFails() {
        MarketQuote aapl = row("AAPL", 1);
        rows.add(aapl);
        when(client.quotes(anyList())).thenThrow(
                new FauxnanceException(FauxnanceException.Kind.UPSTREAM, 503, "down"));

        refresher.cycle(Purpose.POLL, false);

        assertEquals(0, aapl.getCurrentPrice().compareTo(BigDecimal.TEN));
    }

    @Test
    void a429PausesPollingForAMinute() {
        rows.add(row("AAPL", 1));
        when(client.quotes(anyList())).thenThrow(
                new FauxnanceException(FauxnanceException.Kind.RATE_LIMITED, 429, "slow down"));
        refresher.cycle(Purpose.POLL, false);
        refresher.cycle(Purpose.POLL, false);
        verify(client, times(1)).quotes(anyList());
        clock.advance(java.time.Duration.ofSeconds(61));
        refresher.cycle(Purpose.POLL, false);
        verify(client, times(2)).quotes(anyList());
    }

    @Test
    void a401StopsAllCallsForTheDay() {
        rows.add(row("AAPL", 1));
        when(client.quotes(anyList())).thenThrow(
                new FauxnanceException(FauxnanceException.Kind.UNAUTHORIZED, 401, "bad key"));
        refresher.cycle(Purpose.POLL, false);
        clock.advance(java.time.Duration.ofMinutes(5));
        refresher.cycle(Purpose.POLL, false);
        verify(client, times(1)).quotes(anyList());
        assertTrue(true);
    }
}
