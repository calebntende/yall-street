package com.neueda.leap.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AlertTriggeredEvent(
        String eventId,
        String eventType,
        int schemaVersion,
        String occurredAt,
        Long alertId,
        Long userId,
        String username,
        String symbol,
        String direction,
        BigDecimal targetPrice,
        BigDecimal triggeredPrice) {

    public static final String TYPE = "ALERT_TRIGGERED";
}
