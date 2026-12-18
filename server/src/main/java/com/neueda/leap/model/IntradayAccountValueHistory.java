package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "intraday_account_value_history")
public class IntradayAccountValueHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "cash_balance", nullable = false)
    private BigDecimal cashBalance;

    @Column(name = "equity_value", nullable = false)
    private BigDecimal equityValue;

    @Column(name = "total_account_value", nullable = false)
    private BigDecimal totalAccountValue;

    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;

    protected IntradayAccountValueHistory() {}

    public IntradayAccountValueHistory(
            Long userId,
            BigDecimal cashBalance,
            BigDecimal equityValue,
            BigDecimal totalAccountValue,
            LocalDateTime recordedAt) {
        this.userId = userId;
        this.cashBalance = cashBalance;
        this.equityValue = equityValue;
        this.totalAccountValue = totalAccountValue;
        this.recordedAt = recordedAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public BigDecimal getCashBalance() { return cashBalance; }
    public BigDecimal getEquityValue() { return equityValue; }
    public BigDecimal getTotalAccountValue() { return totalAccountValue; }
    public LocalDateTime getRecordedAt() { return recordedAt; }
}
