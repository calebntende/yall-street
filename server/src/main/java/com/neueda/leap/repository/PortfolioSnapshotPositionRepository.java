package com.neueda.leap.repository;

import com.neueda.leap.model.PortfolioSnapshotPosition;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PortfolioSnapshotPositionRepository extends JpaRepository<PortfolioSnapshotPosition, Long> {
    List<PortfolioSnapshotPosition> findAllBySnapshotId(Long snapshotId);
}
