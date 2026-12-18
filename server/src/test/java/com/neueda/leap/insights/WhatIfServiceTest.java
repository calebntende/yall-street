package com.neueda.leap.insights;

import static com.neueda.leap.insights.TestPortfolios.holding;
import static com.neueda.leap.insights.TestPortfolios.props;
import static com.neueda.leap.insights.TestPortfolios.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.neueda.leap.insights.WhatIf.Addition;
import com.neueda.leap.insights.WhatIf.Reduction;
import com.neueda.leap.insights.WhatIf.Request;
import com.neueda.leap.insights.WhatIf.Response;
import com.neueda.leap.insights.WhatIf.SectorShock;
import com.neueda.leap.insights.WhatIf.StockShock;
import com.neueda.leap.insights.ml.ModelInferenceService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class WhatIfServiceTest {

    private final PortfolioSnapshotLoader loader = mock(PortfolioSnapshotLoader.class);
    private WhatIfService service;
    private PortfolioSnapshot before;

    @BeforeEach
    void setUp() {
        InsightProperties props = props();
        service = new WhatIfService(loader, new PortfolioAnalyticsCalculator(props),
                new NeuralInsightService(mock(ModelInferenceService.class)), new SectorCatalog(), props);
        // AAPL 10 x 100 (Technology), XOM 10 x 100 (Energy), cash 1000 -> total 3000.
        before = snapshot(1000, List.of(
                holding("AAPL", 10, 90, 100, null, "Technology"),
                holding("XOM", 10, 100, 100, null, "Energy")), Map.of());
        when(loader.price("SPY")).thenReturn(Optional.of(250.0));
        when(loader.history("SPY")).thenReturn(Optional.empty());
    }

    private Response run(Request r) {
        return service.simulate(before, r);
    }

    private static Request market(double pct) {
        return new Request(pct, null, null, null, null, null);
    }

    private static HttpStatus statusOf(Request r, WhatIfServiceTest t) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> t.run(r));
        return HttpStatus.valueOf(e.getStatusCode().value());
    }

    @Test
    void marketShockScalesInvestedValueAndLeavesCashAlone() {
        Response r = run(market(-10));

        assertEquals(3000, r.before().totalValue(), 1e-9);
        assertEquals(1800, r.after().investedValue(), 1e-9);
        assertEquals(1000, r.after().cash(), 1e-9);
        assertEquals(2800, r.after().totalValue(), 1e-9);
        assertEquals(-200, r.changes().get("totalValue"), 1e-9);
        assertEquals(-200.0 / 3000 * 100, r.changes().get("totalValuePercent"), 1e-9);
    }

    @Test
    void sectorShockOnlyAffectsThatSector() {
        Response r = run(new Request(null, List.of(new SectorShock("Technology", -20.0)), null, null, null, null));

        assertEquals(800, r.after().holdings().stream().filter(h -> h.symbol().equals("AAPL")).findFirst().get().value(), 1e-9);
        assertEquals(1000, r.after().holdings().stream().filter(h -> h.symbol().equals("XOM")).findFirst().get().value(), 1e-9);
    }

    @Test
    void shocksCompoundMultiplicatively() {
        // Market -10% then stock +50% on XOM: 100 * 0.9 * 1.5 = 135 per share.
        Response r = run(new Request(-10.0, null, List.of(new StockShock("XOM", 50.0)), null, null, null));

        assertEquals(1350, r.after().holdings().stream().filter(h -> h.symbol().equals("XOM")).findFirst().get().value(), 1e-9);
    }

    @Test
    void reducingAPositionMovesProceedsToCashWithoutChangingTotalValue() {
        Response r = run(new Request(null, null, null, null, List.of(new Reduction("AAPL", 50.0)), null));

        assertEquals(1500, r.after().cash(), 1e-9);
        assertEquals(3000, r.after().totalValue(), 1e-9);
        assertEquals(5, r.after().holdings().stream().filter(h -> h.symbol().equals("AAPL")).findFirst().get().quantity(), 1e-9);
    }

    @Test
    void addingAPositionIsFundedFromCash() {
        Response r = run(new Request(null, null, null, List.of(new Addition("SPY", 500.0)), null, null));

        assertEquals(500, r.after().cash(), 1e-9);
        assertEquals(3000, r.after().totalValue(), 1e-9);
        var spy = r.after().holdings().stream().filter(h -> h.symbol().equals("SPY")).findFirst().get();
        assertEquals(2, spy.quantity(), 1e-9); // 500 / 250
        assertEquals("Diversified ETF", spy.sector());
    }

    @Test
    void rejectsAdditionsBeyondAvailableCash() {
        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, null, List.of(new Addition("SPY", 1000.01)), null, null), this));
    }

    @Test
    void rejectsOutOfRangeAndMalformedInput() {
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(market(-91), this));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(market(501), this));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(market(Double.NaN), this));
        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, List.of(new StockShock("aapl;drop", 5.0)), null, null, null), this));
        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, null, null, List.of(new Reduction("AAPL", 0.0)), null), this));
        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, null, null, List.of(new Reduction("TSLA", 10.0)), null), this));
        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, null, List.of(new Addition("SPY", -5.0)), null, null), this));
        List<StockShock> tooMany = new ArrayList<>();
        for (int i = 0; i < 21; i++) tooMany.add(new StockShock("AAPL", 1.0));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(new Request(null, null, tooMany, null, null, null), this));
    }

    @Test
    void unknownSymbolWithoutAQuoteCannotBeAdded() {
        when(loader.price("ZZZ")).thenReturn(Optional.empty());

        assertEquals(HttpStatus.BAD_REQUEST,
                statusOf(new Request(null, null, null, List.of(new Addition("ZZZ", 10.0)), null, null), this));
    }

    @Test
    void predefinedScenariosResolveOnTheServer() {
        Response downturn = run(new Request(null, null, null, null, null, "broad_downturn"));
        Response largest = run(new Request(null, null, null, null, null, "LARGEST_HOLDING_DECLINE"));
        Response diversify = run(new Request(null, null, null, null, null, "INCREASED_DIVERSIFICATION"));

        assertEquals(2800, downturn.after().totalValue(), 1e-9);
        assertEquals(2800, largest.after().totalValue(), 1e-9); // 1000 * 0.8 = 800, -200
        // Sell 25% of a 1000 holding = 250 into SPY: invested value unchanged.
        assertEquals(3000, diversify.after().totalValue(), 1e-9);
        assertTrue(diversify.after().holdings().stream().anyMatch(h -> h.symbol().equals("SPY")));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(new Request(null, null, null, null, null, "NOPE"), this));
    }

    @Test
    void neverMutatesTheRealSnapshotAndReportsAssumptions() {
        List<PortfolioSnapshot.Holding> original = List.copyOf(before.holdings());

        Response r = run(new Request(-50.0, null, null, null, List.of(new Reduction("AAPL", 100.0)), null));

        assertEquals(original, before.holdings());
        assertEquals(1000, before.cash(), 1e-9);
        assertFalse(r.assumptions().isEmpty());
        assertTrue(r.after().holdings().stream().noneMatch(h -> h.symbol().equals("AAPL")));
    }

    @Test
    void rateLimiterAllowsTheConfiguredBurstThenRecovers() {
        InsightProperties props = new InsightProperties();
        props.setSimulationRequestsPerWindow(3);
        props.setSimulationWindowSeconds(10);
        long[] now = {0};
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return Instant.ofEpochSecond(now[0]); }
        };
        SimulationRateLimiter limiter = new SimulationRateLimiter(props, clock);

        assertTrue(limiter.tryAcquire(1));
        assertTrue(limiter.tryAcquire(1));
        assertTrue(limiter.tryAcquire(1));
        assertFalse(limiter.tryAcquire(1));
        assertTrue(limiter.tryAcquire(2), "limits are per user");
        now[0] = 11;
        assertTrue(limiter.tryAcquire(1));
    }
}
