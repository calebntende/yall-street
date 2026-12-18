package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "portfolio_snapshots", uniqueConstraints = @UniqueConstraint(columnNames = "order_id"))
public class PortfolioSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "cash_balance", nullable = false)
    private BigDecimal cashBalance;

    @Column(name = "equity_value", nullable = false)
    private BigDecimal equityValue;

    @Column(name = "total_account_value", nullable = false)
    private BigDecimal totalAccountValue;

    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;

    protected PortfolioSnapshot() {}

    public PortfolioSnapshot(Long userId, Long orderId, BigDecimal cashBalance,
            BigDecimal equityValue, BigDecimal totalAccountValue, LocalDateTime recordedAt) {
        this.userId = userId;
        this.orderId = orderId;
        this.cashBalance = cashBalance;
        this.equityValue = equityValue;
        this.totalAccountValue = totalAccountValue;
        this.recordedAt = recordedAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Long getOrderId() { return orderId; }
    public BigDecimal getCashBalance() { return cashBalance; }
    public BigDecimal getEquityValue() { return equityValue; }
    public BigDecimal getTotalAccountValue() { return totalAccountValue; }
    public LocalDateTime getRecordedAt() { return recordedAt; }
}
