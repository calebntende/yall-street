package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "market_quotes")
public class MarketQuote {

    @Id
    private String symbol;

    @Column(name = "current_price", nullable = false)
    private BigDecimal currentPrice;

    @Column(name = "session_open_price", nullable = false)
    private BigDecimal sessionOpenPrice;

    @Column(name = "session_date", nullable = false)
    private LocalDate sessionDate;

    @Column(name = "daily_change_percent")
    private BigDecimal dailyChangePercent;

    @Column(name = "price_as_of", nullable = false)
    private LocalDateTime priceAsOf;

    @Column(nullable = false)
    private String source;

    @Column(name = "real_price")
    private BigDecimal realPrice;

    public static final String SOURCE_REAL = "FAUXNANCE";
    public static final String SOURCE_SYNTHETIC = "FAUXNANCE_SYNTHETIC";

    protected MarketQuote() {}

    public MarketQuote(String symbol) {
        this.symbol = symbol;
    }

    public String getSymbol() { return symbol; }
    public BigDecimal getCurrentPrice() { return currentPrice; }
    public BigDecimal getSessionOpenPrice() { return sessionOpenPrice; }
    public LocalDate getSessionDate() { return sessionDate; }
    public BigDecimal getDailyChangePercent() { return dailyChangePercent; }
    public LocalDateTime getPriceAsOf() { return priceAsOf; }
    public String getSource() { return source; }
    public BigDecimal getRealPrice() { return realPrice; }

    /** Orders fill at the last price Fauxnance reported, never at a smoothed tick. */
    public BigDecimal getTradablePrice() { return realPrice != null ? realPrice : currentPrice; }

    /** Stores a quote received from Fauxnance; {@code previousClose} is the baseline for the day's change. */
    public void applyRealQuote(BigDecimal price, BigDecimal previousClose, BigDecimal changePercent,
            LocalDateTime asOf, LocalDate tradingDate) {
        sessionOpenPrice = previousClose != null ? previousClose : price;
        sessionDate = tradingDate;
        currentPrice = price;
        realPrice = price;
        dailyChangePercent = changePercent;
        priceAsOf = asOf;
        source = SOURCE_REAL;
    }

    /** Stores a smoothed display price between real quotes; it is marked synthetic and never used for fills. */
    public void applySyntheticTick(BigDecimal price, BigDecimal changePercent, LocalDateTime timestamp) {
        currentPrice = price;
        dailyChangePercent = changePercent;
        priceAsOf = timestamp;
        source = SOURCE_SYNTHETIC;
    }

    /** Market closed: show the last real price instead of a smoothed tick. */
    public void freezeAtRealPrice() {
        if (realPrice == null || SOURCE_REAL.equals(source)) return;
        currentPrice = realPrice;
        dailyChangePercent = sessionOpenPrice.signum() == 0 ? dailyChangePercent
                : realPrice.subtract(sessionOpenPrice).divide(sessionOpenPrice, 8, java.math.RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100)).setScale(4, java.math.RoundingMode.HALF_UP);
        source = SOURCE_REAL;
    }

    public void updateFauxnanceQuote(
            BigDecimal price,
            BigDecimal previousClose,
            BigDecimal changePercent,
            LocalDateTime timestamp,
            String providerSource) {
        currentPrice = price;
        if (previousClose != null && previousClose.signum() > 0) sessionOpenPrice = previousClose;
        dailyChangePercent = changePercent;
        priceAsOf = timestamp;
        sessionDate = timestamp.atZone(ZoneId.of("UTC"))
                .withZoneSameInstant(ZoneId.of("America/New_York")).toLocalDate();
        source = providerSource;
    }
}
