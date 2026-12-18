package com.neueda.leap.insights.ml;

import java.util.List;

/**
 * Feature order and units. Risk inputs are annualized volatility (fraction, 0-1.5), max drawdown
 * (0-1), largest holding and sector weights (0-1), mean pairwise correlation (-1..1), HHI (0-1),
 * cash allocation (0-1), recent return (fraction, typically -0.5..0.5), trades per 30 days, and
 * unusual market activity (0+). Anomaly inputs are recent price return, volume ratio, historical
 * volatility, portfolio value change, trading frequency, and concentration change. Both vectors
 * use training-split z-scores; missing/non-finite values become the training mean, then z-scores
 * are clamped to [-8,8].
 */
public final class FeatureSpec {
    private FeatureSpec() {}
    public static final List<String> RISK = List.of("annualizedVolatility", "maximumDrawdown", "largestHoldingWeight", "largestSectorWeight", "averagePairwiseCorrelation", "hhiConcentration", "cashAllocation", "recentPortfolioReturn", "tradesPer30Days", "unusualMarketActivityScore");
    public static final List<String> ANOMALY = List.of("recentPriceReturn", "tradingVolumeRatio", "historicalVolatility", "portfolioValueChange", "recentTradingFrequency", "concentrationChange");
}
