package com.neueda.leap.fauxnance;

import static com.neueda.leap.fauxnance.TestSupport.et;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.fauxnance.FauxnanceModels.Candle;
import com.neueda.leap.fauxnance.FauxnanceModels.Candles;
import com.neueda.leap.fauxnance.TestSupport.MemoryUsageStore;
import com.neueda.leap.fauxnance.TestSupport.MutableClock;
import com.neueda.leap.service.MarketDataProvider.StockFundamentals;
import com.neueda.leap.service.MarketHoursService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FauxnanceMarketDataProviderTest {

    private FauxnanceClient client;
    private YahooFinanceClient yahooClient;
    private MutableClock clock;
    private MemoryUsageStore store;
    private FauxnanceMarketDataProvider provider;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(et(2026, 11, 25, 10, 0));
        store = new MemoryUsageStore();
        client = mock(FauxnanceClient.class);
        yahooClient = mock(YahooFinanceClient.class);
        when(client.configured()).thenReturn(true);
        ApiBudget budget = new ApiBudget(new FauxnanceProperties(), store, new MarketHoursService(java.time.Clock.systemUTC()), clock);
        provider = new FauxnanceMarketDataProvider(client, yahooClient, budget, clock);
        when(client.candles(anyString(), any(), any())).thenReturn(new Candles("AAPL", "1d", "USD", List.of(
                candle("2026-11-10", "100"), candle("2026-11-20", "110"), candle("2026-11-24", "120"))));
    }

    private static Candle candle(String date, String close) {
        BigDecimal value = new BigDecimal(close);
        return new Candle(date, value, value, value, value, value, null, false);
    }

    @Test
    void fetchesOncePerSymbolPerDayAndSharesItAcrossRanges() {
        provider.history("AAPL", "1M");
        provider.history("AAPL", "1Y");
        provider.history("AAPL", "ALL");
        verify(client, times(1)).candles(anyString(), any(), any());
        assertEquals(1, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void refetchesTheNextDay() {
        provider.history("AAPL", "1M");
        clock.set(et(2026, 11, 27, 10, 0));
        provider.history("AAPL", "1M");
        verify(client, times(2)).candles(anyString(), any(), any());
    }

    @Test
    void slicesByRange() {
        assertEquals(2, provider.history("AAPL", "1W").orElseThrow().size());
        assertEquals(3, provider.history("AAPL", "1M").orElseThrow().size());
    }

    @Test
    void slicesSixMonthsOfHistory() {
        when(client.candles(anyString(), any(), any())).thenReturn(new Candles("AAPL", "1d", "USD", List.of(
                candle("2026-04-25", "90"), candle("2026-06-01", "95"), candle("2026-11-24", "120"))));
        assertEquals(2, provider.history("AAPL", "6M").orElseThrow().size());
    }

    @Test
    void leavesOutTodaysStillFormingCandle() {
        when(client.candles(anyString(), any(), any())).thenReturn(new Candles("AAPL", "1d", "USD", List.of(
                candle("2026-11-24", "120"), candle("2026-11-25", "999"))));
        var points = provider.history("AAPL", "1M").orElseThrow();
        assertEquals(1, points.size());
        assertEquals(0, points.get(0).value().compareTo(new BigDecimal("120")));
    }

    @Test
    void intradayIsNotServedFromCandles() {
        assertTrue(provider.history("AAPL", "1D").isEmpty());
        verify(client, times(0)).candles(anyString(), any(), any());
    }

    @Test
    void fallsBackToTheStaleCacheWhenTheApiFails() {
        provider.history("AAPL", "1M");
        clock.set(et(2026, 11, 27, 10, 0));
        when(client.candles(anyString(), any(), any())).thenThrow(
                new FauxnanceException(FauxnanceException.Kind.UPSTREAM, 503, "down"));
        assertEquals(3, provider.history("AAPL", "1M").orElseThrow().size());
        // A failure is not retried for five minutes.
        provider.history("AAPL", "1M");
        verify(client, times(2)).candles(anyString(), any(), any());
        clock.advance(Duration.ofMinutes(6));
        provider.history("AAPL", "1M");
        verify(client, times(3)).candles(anyString(), any(), any());
    }

    @Test
    void returnsNothingWhenThereIsNoCacheAndTheBudgetIsSpent() {
        for (int i = 0; i < 1000; i++) store.tryIncrement(LocalDate.of(2026, 11, 25), 1000);
        assertTrue(provider.history("AAPL", "1M").isEmpty());
        verify(client, times(0)).candles(anyString(), any(), any());
    }

    @Test
    void cachesYahooFundamentalsForTheMarketDayAndRefreshesNextDay() {
        StockFundamentals fundamentals = new StockFundamentals(
                new BigDecimal("1000000"), new BigDecimal("20"), new BigDecimal("12345"),
                new BigDecimal("1.5"), new BigDecimal("0.25"));
        when(yahooClient.fundamentals("AAPL")).thenReturn(fundamentals);

        assertEquals(fundamentals, provider.fundamentals("AAPL").orElseThrow());
        assertEquals(fundamentals, provider.fundamentals("AAPL").orElseThrow());
        verify(yahooClient, times(1)).fundamentals("AAPL");

        clock.set(et(2026, 11, 26, 10, 0));
        assertEquals(fundamentals, provider.fundamentals("AAPL").orElseThrow());
        verify(yahooClient, times(2)).fundamentals("AAPL");
    }
}
