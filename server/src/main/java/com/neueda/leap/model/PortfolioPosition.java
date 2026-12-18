package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;

@Entity
@Table(name = "portfolio_positions")
public class PortfolioPosition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    private String symbol;
    private BigDecimal quantity;

    @Column(name = "average_price")
    private BigDecimal averagePrice;

    protected PortfolioPosition() {}

    public Long getId() { return id; }
    public String getSymbol() { return symbol; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getAveragePrice() { return averagePrice; }

    public PortfolioPosition(Long userId, String symbol, BigDecimal quantity, BigDecimal averagePrice) {
        this.userId = userId;
        this.symbol = symbol;
        this.quantity = quantity;
        this.averagePrice = averagePrice;
    }

    public void addShares(BigDecimal addedQuantity, BigDecimal price) {
        BigDecimal newQuantity = quantity.add(addedQuantity);
        averagePrice = quantity.multiply(averagePrice).add(addedQuantity.multiply(price))
                .divide(newQuantity, 4, java.math.RoundingMode.HALF_UP);
        quantity = newQuantity;
    }

    public void removeShares(BigDecimal soldQuantity) {
        quantity = quantity.subtract(soldQuantity);
    }
}