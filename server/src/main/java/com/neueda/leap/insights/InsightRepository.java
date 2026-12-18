package com.neueda.leap.insights;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InsightRepository extends JpaRepository<Insight, Long> {
    List<Insight> findAllByUserId(Long userId);

    List<Insight> findAllByUserIdOrderByUpdatedAtDesc(Long userId);

    Optional<Insight> findByIdAndUserId(Long id, Long userId);
}
