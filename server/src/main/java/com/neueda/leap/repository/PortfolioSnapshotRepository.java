package com.neueda.leap.repository;

import com.neueda.leap.model.PortfolioSnapshot;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PortfolioSnapshotRepository extends JpaRepository<PortfolioSnapshot, Long> {
    Optional<PortfolioSnapshot> findByUserIdAndOrderId(Long userId, Long orderId);
}
