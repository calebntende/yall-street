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
@Table(name = "trade_history")
public class TradeHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String side;

    @Column(nullable = false)
    private String symbol;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "total_value", nullable = false)
    private BigDecimal totalValue;

    @Column(name = "executed_at", nullable = false)
    private LocalDateTime executedAt;

    protected TradeHistory() {}

    public TradeHistory(Long userId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime executedAt) {
        this.userId = userId;
        this.side = side;
        this.symbol = symbol;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
        this.totalValue = totalValue;
        this.executedAt = executedAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getSide() { return side; }
    public String getSymbol() { return symbol; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public BigDecimal getTotalValue() { return totalValue; }
    public LocalDateTime getExecutedAt() { return executedAt; }
}
