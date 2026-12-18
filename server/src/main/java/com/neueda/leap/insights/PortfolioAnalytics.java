package com.neueda.leap.insights;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Result of one analytics run. Numeric metrics are null when they cannot be computed honestly; {@link #unavailable}
 * then explains why. Fractions are 0-1 (0.25 = 25%).
 */
public record PortfolioAnalytics(
        Instant computedAt,
        boolean empty,
        double totalValue,
        double cash,
        double investedValue,
        double cashWeight,
        List<HoldingView> holdings,
        List<SectorView> sectors,
        Double maxHoldingWeight,
        Double maxSectorWeight,
        Double hhi,
        Double volatility,
        Double maxDrawdown,
        Double sharpeRatio,
        Double averageCorrelation,
        Double portfolioReturn,
        Double benchmarkReturn,
        String benchmarkSymbol,
        Double recentReturn,
        String performanceBasis,
        CorrelationMatrix correlation,
        Performance performance,
        Scores scores,
        Map<String, String> unavailable,
        DataQuality quality) {

    public record HoldingView(String symbol, String sector, double quantity, double value, double weight,
            Double dailyChangePercent, Double returnSinceCostPercent, Double periodReturnPercent) {}

    public record SectorView(String sector, double value, double weight) {}

    public record CorrelationMatrix(List<String> symbols, Double[][] matrix) {}

    /** Series rebased to 100 at the first date. */
    public record Performance(List<String> dates, double[] portfolio, double[] benchmark, String benchmarkSymbol,
            String basis) {}

    public record Factor(String name, Double score, double weight, String detail) {}

    public record Scores(Double healthScore, Double diversificationScore, Double riskScore, String riskClass,
            List<Factor> healthFactors, List<Factor> diversificationFactors, List<Factor> riskFactors,
            String formula) {}

    public record DataQuality(int holdingsWithHistory, int holdingCount, int observations, List<String> notes) {}
}
