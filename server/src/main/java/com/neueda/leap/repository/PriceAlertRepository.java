package com.neueda.leap.repository;

import com.neueda.leap.model.PriceAlert;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PriceAlertRepository extends JpaRepository<PriceAlert, Long> {

    List<PriceAlert> findTop100ByUserIdOrderByCreatedAtDesc(Long userId);

    long countByUserIdAndStatus(Long userId, String status);

    @Query("select a from PriceAlert a where a.symbol = :symbol and a.status = 'ACTIVE' and "
            + "((a.direction = 'ABOVE' and a.targetPrice <= :price) or (a.direction = 'BELOW' and a.targetPrice >= :price))")
    List<PriceAlert> findCrossed(@Param("symbol") String symbol, @Param("price") BigDecimal price);

    /** Atomic ACTIVE to TRIGGERED switch; returns 0 if another consumer or a cancel got there first. */
    @Modifying
    @Query("update PriceAlert a set a.status = 'TRIGGERED', a.triggeredAt = :at, a.triggeredPrice = :price "
            + "where a.id = :id and a.status = 'ACTIVE'")
    int trigger(@Param("id") Long id, @Param("price") BigDecimal price, @Param("at") LocalDateTime at);

    @Modifying
    @Query("update PriceAlert a set a.status = 'CANCELLED' where a.id = :id and a.userId = :userId and a.status = 'ACTIVE'")
    int cancel(@Param("id") Long id, @Param("userId") Long userId);
}
