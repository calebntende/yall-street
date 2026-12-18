package com.neueda.leap.insights;

import static com.neueda.leap.insights.TestPortfolios.holding;
import static com.neueda.leap.insights.TestPortfolios.props;
import static com.neueda.leap.insights.TestPortfolios.series;
import static com.neueda.leap.insights.TestPortfolios.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PortfolioAnalyticsCalculatorTest {

    private final PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(props());

    @Test
    void computesWeightsConcentrationAndCashShare() {
        // AAPL 10 x 100 = 1000, MSFT 30 x 100 = 3000, cash 1000 -> total 5000, invested 4000.
        PortfolioAnalytics a = calculator.compute(snapshot(1000, List.of(
                holding("AAPL", 10, 100, 100, null, "Technology"),
                holding("MSFT", 30, 100, 100, null, "Technology")), Map.of()));

        assertEquals(5000, a.totalValue(), 1e-9);
        assertEquals(4000, a.investedValue(), 1e-9);
        assertEquals(0.2, a.cashWeight(), 1e-12);
        assertEquals("MSFT", a.holdings().get(0).symbol());
        assertEquals(0.75, a.maxHoldingWeight(), 1e-12);
        // HHI = 0.25^2 + 0.75^2 = 0.625
        assertEquals(0.625, a.hhi(), 1e-12);
        assertEquals(1.0, a.maxSectorWeight(), 1e-12);
    }

    @Test
    void doesNotInventHistoryDependentMetrics() {
        PortfolioAnalytics a = calculator.compute(snapshot(0, List.of(
                holding("AAPL", 10, 100, 100, null, "Technology")), Map.of()));

        assertNull(a.volatility());
        assertNull(a.maxDrawdown());
        assertNull(a.sharpeRatio());
        assertNull(a.averageCorrelation());
        assertTrue(a.unavailable().containsKey("volatility"));
    }

    @Test
    void computesMaxDrawdownFromThePriceHistory() {
        // Peak 120, trough 90 -> (120 - 90) / 120 = 25%.
        PortfolioAnalytics a = calculator.compute(snapshot(0, List.of(
                holding("AAPL", 10, 100, 110, null, "Technology")),
                Map.of("AAPL", series(100, 120, 90, 110))));

        assertEquals(0.25, a.maxDrawdown(), 1e-12);
    }

    @Test
    void perfectlyProportionalSeriesHaveCorrelationOne() {
        double[] a = {100, 102, 101, 105, 104, 108};
        double[] b = new double[a.length];
        for (int i = 0; i < a.length; i++) b[i] = a[i] * 2;
        PortfolioAnalytics result = calculator.compute(snapshot(0, List.of(
                holding("AAPL", 1, 100, 108, null, "Technology"),
                holding("MSFT", 1, 200, 216, null, "Technology")),
                Map.of("AAPL", series(a), "MSFT", series(b))));

        assertEquals(1.0, result.averageCorrelation(), 1e-9);
    }

    @Test
    void emptyPortfolioHasNoMetricsAndNoScores() {
        PortfolioAnalytics a = calculator.compute(snapshot(500, List.of(), Map.of()));

        assertTrue(a.empty());
        assertEquals(500, a.totalValue(), 1e-9);
        assertTrue(a.holdings().isEmpty());
        assertNull(a.hhi());
    }

    @Test
    void unknownSectorsAreUnclassifiedNotGuessed() {
        PortfolioAnalytics a = calculator.compute(snapshot(0, List.of(
                holding("ZZZZ", 1, 10, 10, null, PortfolioAnalyticsCalculator.UNCLASSIFIED)), Map.of()));

        assertNull(a.maxSectorWeight());
        assertTrue(a.unavailable().containsKey("sectorAllocation"));
    }

    @Test
    void fundsDoNotCountAsSectorConcentration() {
        PortfolioAnalytics a = calculator.compute(snapshot(0, List.of(
                holding("SPY", 9, 100, 100, null, PortfolioAnalyticsCalculator.FUND_SECTOR),
                holding("AAPL", 1, 100, 100, null, "Technology")), Map.of()));

        assertEquals(0.1, a.maxSectorWeight(), 1e-12);
    }

    @Test
    void scoresStayInRangeAndClassMatchesBands() {
        PortfolioAnalytics a = calculator.compute(snapshot(100, List.of(
                holding("AAPL", 10, 100, 100, null, "Technology"),
                holding("XOM", 10, 100, 100, null, "Energy")),
                Map.of("AAPL", series(100, 90, 95, 80, 85), "XOM", series(100, 101, 102, 103, 104))));

        assertNotNull(a.scores());
        for (Double s : List.of(a.scores().healthScore(), a.scores().diversificationScore(), a.scores().riskScore())) {
            assertTrue(s >= 0 && s <= 100, "score out of range: " + s);
        }
        assertEquals(PortfolioAnalyticsCalculator.classify(a.scores().riskScore()), a.scores().riskClass());
        assertFalse(a.scores().formula().isBlank());
    }

    @Test
    void riskBandBoundaries() {
        assertEquals("LOW", PortfolioAnalyticsCalculator.classify(24.99));
        assertEquals("MODERATE", PortfolioAnalyticsCalculator.classify(25));
        assertEquals("HIGH", PortfolioAnalyticsCalculator.classify(50));
        assertEquals("VERY_HIGH", PortfolioAnalyticsCalculator.classify(75));
    }
}
