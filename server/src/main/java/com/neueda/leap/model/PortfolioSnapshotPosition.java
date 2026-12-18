package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;

@Entity
@Table(name = "portfolio_snapshot_positions",
        uniqueConstraints = @UniqueConstraint(columnNames = {"snapshot_id", "symbol"}))
public class PortfolioSnapshotPosition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "snapshot_id", nullable = false)
    private Long snapshotId;

    @Column(nullable = false, length = 16)
    private String symbol;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "market_value", nullable = false)
    private BigDecimal marketValue;

    protected PortfolioSnapshotPosition() {}

    public PortfolioSnapshotPosition(Long snapshotId, String symbol, BigDecimal quantity, BigDecimal marketValue) {
        this.snapshotId = snapshotId;
        this.symbol = symbol;
        this.quantity = quantity;
        this.marketValue = marketValue;
    }

    public Long getId() { return id; }
    public Long getSnapshotId() { return snapshotId; }
    public String getSymbol() { return symbol; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getMarketValue() { return marketValue; }
}
