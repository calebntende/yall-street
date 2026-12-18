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
@Table(name = "price_alerts")
public class PriceAlert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String symbol;

    /** ABOVE fires when the price reaches the target or higher; BELOW when it reaches the target or lower. */
    @Column(nullable = false)
    private String direction;

    @Column(name = "target_price", nullable = false)
    private BigDecimal targetPrice;

    @Column(nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "triggered_at")
    private LocalDateTime triggeredAt;

    @Column(name = "triggered_price")
    private BigDecimal triggeredPrice;

    protected PriceAlert() {}

    public PriceAlert(Long userId, String symbol, String direction, BigDecimal targetPrice, LocalDateTime createdAt) {
        this.userId = userId;
        this.symbol = symbol;
        this.direction = direction;
        this.targetPrice = targetPrice;
        this.status = "ACTIVE";
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getSymbol() { return symbol; }
    public String getDirection() { return direction; }
    public BigDecimal getTargetPrice() { return targetPrice; }
    public String getStatus() { return status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getTriggeredAt() { return triggeredAt; }
    public BigDecimal getTriggeredPrice() { return triggeredPrice; }
}
