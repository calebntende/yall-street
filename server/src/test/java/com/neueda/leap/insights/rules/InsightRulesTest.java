package com.neueda.leap.insights.rules;

import static com.neueda.leap.insights.TestPortfolios.holding;
import static com.neueda.leap.insights.TestPortfolios.props;
import static com.neueda.leap.insights.TestPortfolios.series;
import static com.neueda.leap.insights.TestPortfolios.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.neueda.leap.insights.InsightProperties;
import com.neueda.leap.insights.InsightResult;
import com.neueda.leap.insights.PortfolioAnalyticsCalculator;
import com.neueda.leap.insights.PortfolioSnapshot;
import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InsightRulesTest {

    private final InsightProperties props = props();
    private final PortfolioAnalyticsCalculator calculator = new PortfolioAnalyticsCalculator(props);

    private RuleEvaluation run(InsightRule rule, PortfolioSnapshot s) {
        return rule.evaluate(new InsightContext(s, calculator.compute(s), props));
    }

    private static Holding tech(String symbol, double value) {
        return holding(symbol, 1, value, value, null, "Technology");
    }

    @Test
    void sectorConcentrationFiresAboveSixtyPercentOnly() {
        var rule = new SectorConcentrationRule();
        // Technology 700 of 1000 invested = 70% -> fires; exactly 60% does not (strictly above).
        var fires = run(rule, snapshot(0, List.of(tech("AAPL", 700), holding("XOM", 1, 300, 300, null, "Energy")), Map.of()));
        var boundary = run(rule, snapshot(0, List.of(tech("AAPL", 600), holding("XOM", 1, 400, 400, null, "Energy")), Map.of()));

        assertEquals(1, fires.triggered().size());
        assertEquals("WARNING", fires.triggered().get(0).severity());
        assertEquals(0.7, fires.triggered().get(0).metric(), 1e-12);
        assertTrue(boundary.triggered().isEmpty());
    }

    @Test
    void sectorConcentrationIsUnavailableWithoutSectorData() {
        var result = run(new SectorConcentrationRule(), snapshot(0, List.of(
                holding("ZZZ", 1, 10, 10, null, PortfolioAnalyticsCalculator.UNCLASSIFIED)), Map.of()));

        assertTrue(result.isUnavailable());
    }

    @Test
    void stockConcentrationFlagsEachLargeHoldingAndExemptsFunds() {
        var rule = new StockConcentrationRule();
        var s = snapshot(0, List.of(tech("AAPL", 310), tech("MSFT", 300), tech("NVDA", 390),
                holding("SPY", 1, 1000, 1000, null, PortfolioAnalyticsCalculator.FUND_SECTOR)), Map.of());
        // Total 2000: AAPL 15.5%, MSFT 15%, NVDA 19.5%, SPY 50% (fund, exempt) -> nothing above 30%.
        assertTrue(run(rule, s).triggered().isEmpty());

        var big = run(rule, snapshot(0, List.of(tech("AAPL", 310), tech("MSFT", 690)), Map.of()));
        assertEquals(List.of("STOCK_CONCENTRATION:MSFT", "STOCK_CONCENTRATION:AAPL"),
                big.triggered().stream().map(InsightResult::ruleKey).toList());
    }

    @Test
    void stockConcentrationBoundaryIsExclusive() {
        var result = run(new StockConcentrationRule(), snapshot(0, List.of(tech("AAPL", 300), tech("MSFT", 700)), Map.of()));

        assertEquals(List.of("STOCK_CONCENTRATION:MSFT"), result.triggered().stream().map(InsightResult::ruleKey).toList());
    }

    @Test
    void priceMovementFiresForBigMovesInEitherDirection() {
        var rule = new PriceMovementRule();
        var s = snapshot(0, List.of(
                holding("AAPL", 1, 100, 100, -0.06, "Technology"),
                holding("MSFT", 1, 100, 100, 0.05, "Technology"),
                holding("NVDA", 1, 100, 100, 0.049, "Technology"),
                holding("AMD", 1, 100, 100, null, "Technology")), Map.of());

        var keys = run(rule, s).triggered().stream().map(InsightResult::ruleKey).toList();

        assertEquals(List.of("PRICE_MOVEMENT:AAPL", "PRICE_MOVEMENT:MSFT"), keys);
        assertEquals("WARNING", run(rule, s).triggered().get(0).severity());
        assertEquals("INFO", run(rule, s).triggered().get(1).severity());
    }

    @Test
    void unusualVolumeIsUnavailableWithoutVolumeData() {
        assertTrue(run(new UnusualVolumeRule(), snapshot(0, List.of(tech("AAPL", 100)), Map.of())).isUnavailable());
    }

    @Test
    void unusualVolumeFiresAtTwiceAverage() {
        var s = new PortfolioSnapshot(java.time.Instant.now(), 0, List.of(tech("AAPL", 100), tech("MSFT", 100)), Map.of(),
                "SPY", PortfolioSnapshot.Series.empty(), new double[0], 0, null, Map.of("AAPL", 2.0, "MSFT", 1.99), null);

        var keys = run(new UnusualVolumeRule(), s).triggered().stream().map(InsightResult::ruleKey).toList();

        assertEquals(List.of("UNUSUAL_VOLUME:AAPL"), keys);
    }

    @Test
    void highCorrelationFiresForNearIdenticalMovers() {
        double[] a = {100, 102, 101, 105, 104, 108};
        double[] b = {50, 51, 50.5, 52.5, 52, 54};
        var s = snapshot(0, List.of(tech("AAPL", 100), tech("MSFT", 100)), Map.of("AAPL", series(a), "MSFT", series(b)));

        var result = run(new HighCorrelationRule(), s);

        assertEquals(1, result.triggered().size());
        assertTrue(result.triggered().get(0).metric() > 0.99);
    }

    @Test
    void highCorrelationIsUnavailableWithoutHistory() {
        assertTrue(run(new HighCorrelationRule(), snapshot(0, List.of(tech("AAPL", 100), tech("MSFT", 100)), Map.of()))
                .isUnavailable());
    }

    @Test
    void cashConcentrationUsesTotalAccountValue() {
        var rule = new CashConcentrationRule();
        // Cash 450 of 1000 total = 45% -> fires; 400 of 1000 = exactly 40% -> does not.
        assertEquals(1, run(rule, snapshot(450, List.of(tech("AAPL", 550)), Map.of())).triggered().size());
        assertTrue(run(rule, snapshot(400, List.of(tech("AAPL", 600)), Map.of())).triggered().isEmpty());
    }

    @Test
    void benchmarkRulesAreMutuallyExclusiveAndNeedBothReturns() {
        // Portfolio +10%, benchmark +2% -> outperformance only.
        var s = snapshot(0, List.of(tech("AAPL", 110)),
                Map.of("AAPL", series(100, 120, 90, 110), "SPY", series(100, 105, 95, 102)));

        assertEquals(1, run(new BenchmarkOutperformanceRule(), s).triggered().size());
        assertTrue(run(new BenchmarkUnderperformanceRule(), s).triggered().isEmpty());
        assertTrue(run(new BenchmarkOutperformanceRule(), snapshot(0, List.of(tech("AAPL", 110)), Map.of())).isUnavailable());
    }

    @Test
    void tradingFrequencyNeedsMinimumTradesAndABaseline() {
        var rule = new TradingFrequencyRule();
        java.util.function.BiFunction<Integer, Double, PortfolioSnapshot> with = (trades, baseline) -> new PortfolioSnapshot(
                java.time.Instant.now(), 0, List.of(tech("AAPL", 100)), Map.of(), "SPY",
                PortfolioSnapshot.Series.empty(), new double[0], trades, baseline, Map.of(), null);

        assertEquals(1, run(rule, with.apply(10, 4.0)).triggered().size());      // 2.5x baseline
        assertEquals(1, run(rule, with.apply(8, 4.0)).triggered().size());        // exactly 2.0x fires (>= multiple)
        assertTrue(run(rule, with.apply(4, 1.0)).triggered().isEmpty());          // below the 5-trade minimum
        assertTrue(run(rule, with.apply(10, null)).isUnavailable());              // nothing to compare with
        assertTrue(run(rule, with.apply(7, 4.0)).triggered().isEmpty());          // 1.75x
    }

    @Test
    void engineIsolatesAFailingRule() {
        InsightRule broken = new InsightRule() {
            @Override public String id() { return "BROKEN"; }
            @Override public String category() { return "CASH"; }
            @Override public RuleEvaluation evaluate(InsightContext ctx) { throw new IllegalStateException("boom"); }
        };
        var engine = new InsightEngine(List.of(broken, new CashConcentrationRule()));
        var s = snapshot(900, List.of(tech("AAPL", 100)), Map.of());

        var runs = engine.run(new InsightContext(s, calculator.compute(s), props));

        assertTrue(runs.get(0).evaluation().isUnavailable());
        assertEquals(1, engine.triggered(runs).size());
    }
}
