package com.neueda.leap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.Company;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.service.SymbolSearchService;
import java.util.List;
import org.junit.jupiter.api.Test;

class SymbolSearchServiceTest {

    private final CompanyRepository repository = mock(CompanyRepository.class);
    private final SymbolSearchService service = new SymbolSearchService(repository);

    SymbolSearchServiceTest() {
        when(repository.findAllByOrderBySymbol()).thenReturn(List.of(
                new Company("AMZN", "Amazon.com Inc.", "NASDAQ", "Equity"),
                new Company("TSLA", "Tesla Inc.", "NASDAQ", "Equity"),
                new Company("TSLL", "Direxion Daily TSLA Bull 2X Shares", "NASDAQ", "ETF"),
                new Company("SPY", "SPDR S&P 500 ETF", "NYSE Arca", "ETF")));
    }

    @Test
    void ranksExactSymbolThenSymbolPrefixThenNameMatches() {
        assertEquals(List.of("TSLA", "TSLL"), symbols("tsla", 10));
        assertEquals(List.of("TSLA", "TSLL"), symbols("TS", 10));
    }

    @Test
    void matchesCompanyNames() {
        assertEquals(List.of("TSLA"), symbols("tesla", 10));
        assertEquals(List.of("SPY"), symbols("500", 10));
    }

    @Test
    void honoursLimitAndRejectsBlankOrOversizedQueries() {
        assertEquals(1, symbols("ts", 1).size());
        assertTrue(symbols("   ", 10).isEmpty());
        assertTrue(symbols("x".repeat(41), 10).isEmpty());
        assertTrue(symbols("zzzz", 10).isEmpty());
    }

    private List<String> symbols(String query, int limit) {
        return service.search(query, limit).stream().map(SymbolSearchService.Result::symbol).toList();
    }
}
