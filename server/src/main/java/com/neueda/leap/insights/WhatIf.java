package com.neueda.leap.insights;

import java.util.List;
import java.util.Map;

/** Request and response shapes for the read-only what-if simulator. */
public final class WhatIf {
    private WhatIf() {}

    public record SectorShock(String sector, Double percent) {}

    public record StockShock(String symbol, Double percent) {}

    /** Buy {@code amount} dollars of the symbol using cash. */
    public record Addition(String symbol, Double amount) {}

    /** Sell {@code percent} (0-100] of the current position; proceeds go to cash. */
    public record Reduction(String symbol, Double percent) {}

    public record Request(Double marketShockPercent, List<SectorShock> sectorShocks, List<StockShock> stockShocks,
            List<Addition> additions, List<Reduction> reductions, String scenario) {}

    public record Scenario(String id, String name, String description) {}

    public record HoldingLine(String symbol, String sector, double quantity, double price, double value, double weight) {}

    public record SectorLine(String sector, double value, double weight) {}

    /** One side of the comparison. Nullable fields could not be computed honestly. */
    public record State(
            double totalValue, double investedValue, double cash, double unrealizedPnl, Double unrealizedPnlPercent,
            Double diversificationScore, Double healthScore, Double riskScore, String ruleRiskClass, String neuralRiskClass,
            Double maxHoldingWeight, Double maxSectorWeight, Double hhi, Double volatility, Double averageCorrelation,
            List<HoldingLine> holdings, List<SectorLine> sectors) {}

    public record Response(String scenario, State before, State after, Map<String, Double> changes,
            List<String> assumptions, List<String> warnings, Map<String, String> unavailable) {}
}
