package com.neueda.leap.insights;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Everything the analytics need, already loaded: pure data so the same logic serves live, Kafka and what-if runs. */
public record PortfolioSnapshot(
        Instant asOf,
        double cash,
        List<Holding> holdings,
        /** Daily closes by symbol (held symbols, and the benchmark under {@link #benchmarkSymbol}). */
        Map<String, Series> histories,
        String benchmarkSymbol,
        /** Account value history (oldest first) and net external cash flows per period; empty flows mean none. */
        Series accountValues,
        double[] cashFlows,
        int tradesLast30Days,
        /** Average trades per 30 days over the baseline window before the recent 30 days; null when unknown. */
        Double baselineTradesPer30Days,
        /** Symbol -> volume / historical average volume. Empty when no volume data exists. */
        Map<String, Double> volumeRatios,
        /** HHI stored by the previous analytics run, used for the concentration-change feature. */
        Double previousHhi) {

    public record Holding(String symbol, double quantity, double averageCost, double price,
            Double dailyChange, String sector) {
        public double value() {
            return quantity * price;
        }
    }

    /** Dated numeric series; dates are ISO yyyy-MM-dd and ascending. */
    public record Series(List<String> dates, double[] values) {
        public static Series empty() {
            return new Series(List.of(), new double[0]);
        }

        public int size() {
            return values == null ? 0 : values.length;
        }
    }

    public double invested() {
        return holdings.stream().mapToDouble(Holding::value).sum();
    }

    public double total() {
        return cash + invested();
    }
}
