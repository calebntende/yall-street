package com.neueda.leap.repository;

import com.neueda.leap.model.AccountValueHistory;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountValueHistoryRepository extends JpaRepository<AccountValueHistory, Long> {
    List<AccountValueHistory> findTop90ByUserIdOrderByRecordedAtDesc(Long userId);

    List<AccountValueHistory> findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
            Long userId, LocalDateTime start, LocalDateTime end);

    boolean existsByUserIdAndRecordedAt(Long userId, LocalDateTime recordedAt);
}
