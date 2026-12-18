package com.neueda.leap.kafka;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Version 1 event emitted after a trade and its account changes commit. */
public record TradeExecutedEvent(
        UUID eventId,
        String eventType,
        int schemaVersion,
        Long tradeId,
        Long orderId,
        Long accountId,
        Long userId,
        String stockSymbol,
        TradeType tradeType,
        BigDecimal quantity,
        BigDecimal executionPrice,
        BigDecimal totalAmount,
        String currency,
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        Instant executionTimestamp,
        String correlationId,
        String orderType,
        BigDecimal limitPrice) {

    public TradeExecutedEvent(UUID eventId, String eventType, int schemaVersion, Long tradeId, Long orderId,
            Long accountId, Long userId, String stockSymbol, TradeType tradeType, BigDecimal quantity,
            BigDecimal executionPrice, BigDecimal totalAmount, String currency, Instant executionTimestamp,
            String correlationId) {
        this(eventId, eventType, schemaVersion, tradeId, orderId, accountId, userId, stockSymbol, tradeType,
                quantity, executionPrice, totalAmount, currency, executionTimestamp, correlationId, "MARKET", null);
    }

    public static final int SCHEMA_VERSION = 1;
    public static final String TYPE = "TRADE_EXECUTED";

    public enum TradeType {
        BUY,
        SELL
    }
}
