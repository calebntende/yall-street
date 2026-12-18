package com.neueda.leap.insights;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Rule thresholds and analytics settings (app.insights.*). Fractions are 0-1 (0.60 = 60%). */
@ConfigurationProperties(prefix = "app.insights")
public class InsightProperties {

    /** A single sector above this share of invested assets triggers a concentration insight. */
    private double sectorConcentration = 0.60;
    /** A single holding above this share of invested assets triggers a concentration insight. */
    private double stockConcentration = 0.30;
    /** Absolute daily change (fraction) at which a price movement is significant. */
    private double priceMove = 0.05;
    /** Volume must exceed this multiple of its historical average to be unusual. */
    private double volumeMultiple = 2.0;
    /** Pairwise Pearson correlation above this value is flagged. */
    private double highCorrelation = 0.80;
    /** Cash above this share of total account value is flagged. */
    private double cashConcentration = 0.40;
    /** Recent 30-day trade count must exceed this multiple of the baseline 30-day average. */
    private double tradingFrequencyMultiple = 2.0;
    /** Minimum number of recent trades before a frequency insight is considered. */
    private int tradingFrequencyMinTrades = 5;
    /** Return gap (fraction) at or below which outperformance/underperformance is not reported. */
    private double benchmarkMargin = 0.0;
    /** Minimum aligned daily return observations for volatility, drawdown, Sharpe and correlation. */
    private int minObservations = 20;
    private String benchmarkSymbol = "SPY";
    private String historyRange = "1Y";
    /** Annual risk-free rate used by the Sharpe ratio. */
    private double riskFreeRate = 0.04;
    private int tradingDaysPerYear = 252;
    /** An insight not re-confirmed within this many hours expires. */
    private int expiryHours = 72;
    /** A change in an insight's headline value larger than this fraction regenerates it (and reopens a dismissed one). */
    private double materialChange = 0.15;
    /** Stored analytics older than this are recomputed when requested. */
    private int staleSeconds = 60;
    /** Maximum simulation requests per user in the rate window. */
    private int simulationRequestsPerWindow = 12;
    private int simulationWindowSeconds = 10;

    public double getSectorConcentration() { return sectorConcentration; }
    public void setSectorConcentration(double v) { this.sectorConcentration = v; }
    public double getStockConcentration() { return stockConcentration; }
    public void setStockConcentration(double v) { this.stockConcentration = v; }
    public double getPriceMove() { return priceMove; }
    public void setPriceMove(double v) { this.priceMove = v; }
    public double getVolumeMultiple() { return volumeMultiple; }
    public void setVolumeMultiple(double v) { this.volumeMultiple = v; }
    public double getHighCorrelation() { return highCorrelation; }
    public void setHighCorrelation(double v) { this.highCorrelation = v; }
    public double getCashConcentration() { return cashConcentration; }
    public void setCashConcentration(double v) { this.cashConcentration = v; }
    public double getTradingFrequencyMultiple() { return tradingFrequencyMultiple; }
    public void setTradingFrequencyMultiple(double v) { this.tradingFrequencyMultiple = v; }
    public int getTradingFrequencyMinTrades() { return tradingFrequencyMinTrades; }
    public void setTradingFrequencyMinTrades(int v) { this.tradingFrequencyMinTrades = v; }
    public double getBenchmarkMargin() { return benchmarkMargin; }
    public void setBenchmarkMargin(double v) { this.benchmarkMargin = v; }
    public int getMinObservations() { return minObservations; }
    public void setMinObservations(int v) { this.minObservations = v; }
    public String getBenchmarkSymbol() { return benchmarkSymbol; }
    public void setBenchmarkSymbol(String v) { this.benchmarkSymbol = v; }
    public String getHistoryRange() { return historyRange; }
    public void setHistoryRange(String v) { this.historyRange = v; }
    public double getRiskFreeRate() { return riskFreeRate; }
    public void setRiskFreeRate(double v) { this.riskFreeRate = v; }
    public int getTradingDaysPerYear() { return tradingDaysPerYear; }
    public void setTradingDaysPerYear(int v) { this.tradingDaysPerYear = v; }
    public int getExpiryHours() { return expiryHours; }
    public void setExpiryHours(int v) { this.expiryHours = v; }
    public double getMaterialChange() { return materialChange; }
    public void setMaterialChange(double v) { this.materialChange = v; }
    public int getStaleSeconds() { return staleSeconds; }
    public void setStaleSeconds(int v) { this.staleSeconds = v; }
    public int getSimulationRequestsPerWindow() { return simulationRequestsPerWindow; }
    public void setSimulationRequestsPerWindow(int v) { this.simulationRequestsPerWindow = v; }
    public int getSimulationWindowSeconds() { return simulationWindowSeconds; }
    public void setSimulationWindowSeconds(int v) { this.simulationWindowSeconds = v; }
}
