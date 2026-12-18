package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.fauxnance.ApiBudget;
import com.neueda.leap.fauxnance.FauxnanceClient;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchItem;
import com.neueda.leap.fauxnance.FauxnanceModels.BatchQuotes;
import com.neueda.leap.fauxnance.FauxnanceModels.Quote;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class MarketIndicesServiceTest {

    private final FauxnanceClient client = mock(FauxnanceClient.class);
    private final ApiBudget budget = mock(ApiBudget.class);
    private final MarketHoursService hours = mock(MarketHoursService.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final MarketIndicesService service =
            new MarketIndicesService(client, budget, hours, messaging, Clock.systemUTC());

    @Test
    void servesProxyQuotesFromOneCachedCallAndNeverInventsMissingOnes() {
        when(client.configured()).thenReturn(true);
        when(budget.tryAcquire(any())).thenReturn(true);
        Quote spy = new Quote("SPY", new BigDecimal("500.10"), "USD", new BigDecimal("2.5"),
                new BigDecimal("0.50"), new BigDecimal("497.60"), null, "REGULAR");
        when(client.quotes(any())).thenReturn(new BatchQuotes(List.of(new BatchItem("SPY", "x", false, spy, null))));
        when(hours.isMarketOpenAt(any())).thenReturn(true);

        service.loadOnStartup();
        var first = service.snapshot();
        service.snapshot();

        verify(client, times(1)).quotes(any());
        assertEquals("OPEN", first.marketStatus());
        assertEquals(new BigDecimal("500.10"), first.indices().get(0).value());
        assertTrue(first.indices().get(0).proxy());
        assertNull(first.indices().get(1).value());
        assertEquals("UNAVAILABLE", first.indices().get(1).status());
        assertEquals(4, first.indices().size());
        assertEquals(List.of("SPX", "DJI", "IXIC", "RUT", "US10Y", "VIX", "GOLD", "BTCUSD"),
                first.ticker().stream().map(i -> i.symbol()).toList());
        verify(messaging).convertAndSend(any(String.class), any(Object.class));
    }
}
