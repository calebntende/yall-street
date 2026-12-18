package com.neueda.leap.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

/** Version 1 of the order event contract shared by orders.placed, orders.filled, orders.rejected and orders.cancelled. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEvent(
        String eventId,
        String eventType,
        int schemaVersion,
        String occurredAt,
        String origin,
        Long orderId,
        String clientOrderId,
        Long userId,
        String username,
        String symbol,
        String side,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        String status,
        String rejectionCode,
        String rejectionReason,
        String executedAt,
        String orderType,
        java.math.BigDecimal limitPrice) {

    public OrderEvent(String eventId, String eventType, int schemaVersion, String occurredAt, String origin,
            Long orderId, String clientOrderId, Long userId, String username, String symbol, String side,
            java.math.BigDecimal quantity, java.math.BigDecimal unitPrice, java.math.BigDecimal totalAmount,
            String status, String rejectionCode, String rejectionReason, String executedAt) {
        this(eventId, eventType, schemaVersion, occurredAt, origin, orderId, clientOrderId, userId, username,
                symbol, side, quantity, unitPrice, totalAmount, status, rejectionCode, rejectionReason, executedAt,
                "MARKET", null);
    }

    public static final int SCHEMA_VERSION = 1;

    public static final String PLACED = "ORDER_PLACED";
    public static final String FILLED = "ORDER_FILLED";
    public static final String REJECTED = "ORDER_REJECTED";
    public static final String CANCELLED = "ORDER_CANCELLED";

    /** The order was handled while the caller waited. */
    public static final String ORIGIN_PLACEMENT = "PLACEMENT";
    /** The order was queued while the market was closed and handled later by the scheduler. */
    public static final String ORIGIN_SCHEDULED = "SCHEDULED";
}
