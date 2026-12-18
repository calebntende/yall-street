package com.neueda.leap.repository;

import com.neueda.leap.model.MarketQuote;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketQuoteRepository extends JpaRepository<MarketQuote, String> {
    List<MarketQuote> findAllBySymbolIn(Collection<String> symbols);
}
