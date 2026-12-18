package com.neueda.leap.repository;

import java.time.LocalDateTime;

public interface TradeActivityRecord {
    Long getId();
    Long getUserId();
    String getSymbol();
    String getSide();
    LocalDateTime getExecutedAt();
}
