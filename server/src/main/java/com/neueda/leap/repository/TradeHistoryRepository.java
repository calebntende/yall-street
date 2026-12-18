package com.neueda.leap.repository;

import com.neueda.leap.model.TradeHistory;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TradeHistoryRepository extends JpaRepository<TradeHistory, Long> {
    List<TradeHistory> findTop50ByOrderByExecutedAtDesc();

    List<TradeHistory> findTop10ByUserIdOrderByExecutedAtDesc(Long userId);

    long countByUserIdAndIdLessThan(Long userId, Long id);

    /** Trades with {@code from <= executedAt < to}. */
    @Query("select count(t) from TradeHistory t where t.userId = :userId and t.executedAt >= :from and t.executedAt < :to")
    long countExecutedBetween(@Param("userId") Long userId,
            @Param("from") java.time.LocalDateTime from, @Param("to") java.time.LocalDateTime to);

    @Query(value = """
            SELECT t.id AS id,
                   t.user_id AS "userId",
                   t.symbol AS symbol,
                   t.side AS side,
                   t.executed_at AS "executedAt"
            FROM trade_history t
            WHERE t.id > :lastTradeId
            ORDER BY t.id
            """, nativeQuery = true)
    List<TradeActivityRecord> findActivityRecordsAfterId(
            @Param("lastTradeId") Long lastTradeId, Pageable pageable);
}
