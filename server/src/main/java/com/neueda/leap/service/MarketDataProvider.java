package com.neueda.leap.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Source of historical prices and fundamentals. Return Optional.empty() when nothing is available for a
 * symbol; the stock endpoints then show only the latest quote and "unavailable" fundamentals.
 */
public interface MarketDataProvider {

    record Point(String timestamp, BigDecimal value) {}

    record StockFundamentals(
            BigDecimal marketCap, BigDecimal peRatio, BigDecimal volume,
            BigDecimal dividendYield, BigDecimal quarterlyDividend) {}

    Optional<StockFundamentals> fundamentals(String symbol);

    /** Range is one of 1D, 1W, 1M, 3M, 1Y, 5Y, 10Y, ALL; points are oldest first. */
    Optional<List<Point>> history(String symbol, String range);
}
