package com.neueda.leap.repository;

import com.neueda.leap.model.IntradayAccountValueHistory;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;

public interface IntradayAccountValueHistoryRepository
        extends JpaRepository<IntradayAccountValueHistory, Long> {

    List<IntradayAccountValueHistory> findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
            Long userId, LocalDateTime start, LocalDateTime end);

    /** Atomic insert-or-update for one user and minute, so the cron job and the fill consumer cannot collide. */
    @Modifying
    @Query(value = "INSERT INTO intraday_account_value_history "
            + "(user_id, cash_balance, equity_value, total_account_value, recorded_at) "
            + "VALUES (:userId, :cash, :equity, :total, :recordedAt) "
            + "ON CONFLICT (user_id, recorded_at) DO UPDATE SET cash_balance = EXCLUDED.cash_balance, "
            + "equity_value = EXCLUDED.equity_value, total_account_value = EXCLUDED.total_account_value",
            nativeQuery = true)
    void upsert(@Param("userId") Long userId, @Param("cash") BigDecimal cash, @Param("equity") BigDecimal equity,
            @Param("total") BigDecimal total, @Param("recordedAt") LocalDateTime recordedAt);
}
