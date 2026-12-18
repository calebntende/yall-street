package com.neueda.leap.repository;

import com.neueda.leap.model.WatchlistSymbol;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WatchlistSymbolRepository extends JpaRepository<WatchlistSymbol, Long> {
    List<WatchlistSymbol> findAllByUserIdOrderById(Long userId);
    List<WatchlistSymbol> findAllByUserIdOrderByIdDesc(Long userId);
    boolean existsByUserIdAndSymbol(Long userId, String symbol);
}