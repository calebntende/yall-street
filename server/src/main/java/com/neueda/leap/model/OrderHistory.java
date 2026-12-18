package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import com.neueda.leap.service.MarketHoursService;
import java.time.LocalDateTime;

@Entity
@Table(name = "order_history")
public class OrderHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String side;

    @Column(name = "order_type", nullable = false)
    private String orderType = "MARKET";

    @Column(name = "limit_price")
    private BigDecimal limitPrice;

    @Column(nullable = false)
    private String symbol;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(nullable = false)
    private String status;

    @Column(name = "unit_price")
    private BigDecimal unitPrice;

    @Column(name = "total_value")
    private BigDecimal totalValue;

    @Column(name = "submitted_at", nullable = false)
    private LocalDateTime submittedAt;

    @Column(name = "executed_at")
    private LocalDateTime executedAt;

    @Column(name = "settled_at")
    private LocalDateTime settledAt;

    @Column(name = "status_changed_at")
    private LocalDateTime statusChangedAt;

    @Column(name = "rejection_code")
    private String rejectionCode;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "notes", length = 4000)
    private String notes;

    @Column(name = "quoted_price")
    private BigDecimal quotedPrice;

    @Column(name = "client_order_id", length = 64)
    private String clientOrderId;

    protected OrderHistory() {}

    private OrderHistory(Long userId, String side, String symbol, BigDecimal quantity,
            String status, BigDecimal unitPrice, BigDecimal totalValue,
            LocalDateTime submittedAt, LocalDateTime executedAt,
            String rejectionCode, String rejectionReason) {
        this.userId = userId;
        this.side = side;
        this.symbol = symbol;
        this.quantity = quantity;
        this.status = status;
        this.unitPrice = unitPrice;
        this.totalValue = totalValue;
        this.submittedAt = submittedAt;
        this.executedAt = executedAt;
        this.rejectionCode = rejectionCode;
        this.rejectionReason = rejectionReason;
    }

    public static OrderHistory executed(Long userId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime submittedAt, LocalDateTime executedAt) {
        return executed(userId, side, symbol, quantity, unitPrice, totalValue, submittedAt, executedAt,
                "MARKET", null);
    }

    public static OrderHistory executed(Long userId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime submittedAt, LocalDateTime executedAt,
            String orderType, BigDecimal limitPrice) {
        OrderHistory order = new OrderHistory(userId, side, symbol, quantity, "EXECUTED", unitPrice,
                totalValue, submittedAt, executedAt, null, null);
        order.setOrderType(orderType, limitPrice);
        return order;
    }

    public static OrderHistory rejected(Long userId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime submittedAt,
            String rejectionCode, String rejectionReason) {
        OrderHistory order = new OrderHistory(userId, side, symbol, quantity, "REJECTED", unitPrice,
                totalValue, submittedAt, null, rejectionCode, rejectionReason);
        order.statusChangedAt = submittedAt;
        return order;
    }

    public static OrderHistory pending(Long userId, String side, String symbol, BigDecimal quantity,
            LocalDateTime submittedAt) {
        return pending(userId, side, symbol, quantity, submittedAt, null);
    }

    public static OrderHistory pending(Long userId, String side, String symbol, BigDecimal quantity,
            LocalDateTime submittedAt, BigDecimal quotedPrice) {
        return pending(userId, side, symbol, quantity, submittedAt, quotedPrice, "MARKET", null);
    }

    public static OrderHistory pending(Long userId, String side, String symbol, BigDecimal quantity,
            LocalDateTime submittedAt, BigDecimal quotedPrice, String orderType, BigDecimal limitPrice) {
        OrderHistory order = new OrderHistory(userId, side, symbol, quantity, "PENDING", null,
                null, submittedAt, null, null, null);
        order.quotedPrice = quotedPrice;
        order.setOrderType(orderType, limitPrice);
        return order;
    }

    public static OrderHistory rejected(Long userId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime submittedAt,
            String rejectionCode, String rejectionReason, String orderType, BigDecimal limitPrice) {
        OrderHistory order = rejected(userId, side, symbol, quantity, unitPrice, totalValue, submittedAt,
                rejectionCode, rejectionReason);
        order.setOrderType(orderType, limitPrice);
        return order;
    }

    public void markExecuted(BigDecimal unitPrice, BigDecimal totalValue, LocalDateTime executedAt) {
        this.status = "EXECUTED";
        this.unitPrice = unitPrice;
        this.totalValue = totalValue;
        this.executedAt = executedAt;
        this.rejectionCode = null;
        this.rejectionReason = null;
    }

    public void assignSettledAt(LocalDateTime settledAt) {
        this.settledAt = settledAt;
    }

    public boolean isSettled(LocalDateTime now) {
        return "EXECUTED".equals(status) && settledAt != null && !now.isBefore(settledAt);
    }

    public void markRejected(String rejectionCode, String rejectionReason) {
        this.status = "REJECTED";
        this.executedAt = null;
        this.rejectionCode = rejectionCode;
        this.rejectionReason = rejectionReason;
        this.statusChangedAt = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
    }

    public void markCancelled() {
        this.status = "CANCELLED";
        this.statusChangedAt = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getSide() { return side; }
    public String getOrderType() { return orderType; }
    public BigDecimal getLimitPrice() { return limitPrice; }
    public String getSymbol() { return symbol; }
    public BigDecimal getQuantity() { return quantity; }
    public String getStatus() { return status; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public BigDecimal getTotalValue() { return totalValue; }
    public LocalDateTime getSubmittedAt() { return submittedAt; }
    public LocalDateTime getExecutedAt() { return executedAt; }
    public LocalDateTime getStatusChangedAt() { return statusChangedAt; }
    public LocalDateTime getSettledAt() { return settledAt; }
    public String getRejectionCode() { return rejectionCode; }
    public String getRejectionReason() { return rejectionReason; }
    public String getNotes() { return notes; }
    public BigDecimal getQuotedPrice() { return quotedPrice; }
    public String getClientOrderId() { return clientOrderId; }
    public void assignClientOrderId(String clientOrderId) { this.clientOrderId = clientOrderId; }
    public void updateNotes(String notes) { this.notes = notes; }

    private void setOrderType(String orderType, BigDecimal limitPrice) {
        this.orderType = orderType;
        this.limitPrice = limitPrice;
    }
}
