package com.neueda.leap.repository;

import com.neueda.leap.model.OrderHistory;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

public interface OrderHistoryRepository extends JpaRepository<OrderHistory, Long>, JpaSpecificationExecutor<OrderHistory> {
    List<OrderHistory> findTop100ByUserIdOrderBySubmittedAtDesc(Long userId);

    List<OrderHistory> findTop50ByOrderTypeAndStatusOrderBySubmittedAtDescIdDesc(String orderType, String status);

    Optional<OrderHistory> findByIdAndUserId(Long id, Long userId);

    Optional<OrderHistory> findByUserIdAndClientOrderId(Long userId, String clientOrderId);

    Optional<OrderHistory> findTopByUserIdAndStatusOrderByExecutedAtDescIdDesc(Long userId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderHistory o where o.id = :id and o.userId = :userId")
    Optional<OrderHistory> findByIdAndUserIdForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    List<OrderHistory> findByUserIdAndStatus(Long userId, String status);

    long countBySubmittedAtGreaterThanEqualAndSubmittedAtLessThan(
            LocalDateTime start, LocalDateTime end);

    @Query("""
            select coalesce(sum(o.totalValue), 0)
            from OrderHistory o
            where o.status = 'EXECUTED'
              and o.executedAt >= :start
              and o.executedAt < :end
            """)
    BigDecimal sumExecutedTotalValueBetween(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderHistory o where o.status = :status order by o.submittedAt, o.id")
    List<OrderHistory> findByStatusForUpdate(@Param("status") String status, Pageable pageable);

    @Query("""
            select o from OrderHistory o
            where o.status = 'EXECUTED'
              and o.executedAt >= :start
              and o.executedAt < :end
            """)
    List<OrderHistory> findExecutedBetween(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    List<OrderHistory> findTop20ByStatusAndSubmittedAtGreaterThanEqualOrderBySubmittedAtDesc(
            String status, LocalDateTime start);

    List<OrderHistory> findTop20ByStatusAndSubmittedAtBetweenOrderBySubmittedAtDesc(
            String status, LocalDateTime start, LocalDateTime end);
}
