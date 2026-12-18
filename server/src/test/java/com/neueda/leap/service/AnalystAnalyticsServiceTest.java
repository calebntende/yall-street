package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.repository.ClientActivityProjectionRepository;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.ClassSymbolTotal;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.DailyInstrumentActivity;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.SymbolTotal;
import com.neueda.leap.repository.TradeActivityRecord;
import com.neueda.leap.repository.TradeHistoryRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.web.server.ResponseStatusException;

class AnalystAnalyticsServiceTest {

    private TradeHistoryRepository tradeHistoryRepository;
    private InstrumentActivityProjectionRepository projectionRepository;
    private ClientActivityProjectionRepository clientRepository;
    private AnalystAnalyticsService service;

    @BeforeEach
    void setUp() {
        tradeHistoryRepository = mock(TradeHistoryRepository.class);
        projectionRepository = mock(InstrumentActivityProjectionRepository.class);
        clientRepository = mock(ClientActivityProjectionRepository.class);
        service = new AnalystAnalyticsService(tradeHistoryRepository, projectionRepository, clientRepository);
    }

    @Test
    void projectsEveryUsersExecutionsAndAdvancesTheCheckpoint() {
        TradeActivityRecord clientTrade = trade(11L, "AAPL", "BUY", LocalDateTime.of(2026, 11, 3, 10, 0));
        TradeActivityRecord staffTrade = trade(12L, "GOOGL", "SELL", LocalDateTime.of(2026, 11, 3, 11, 0));
        when(projectionRepository.lockLastProjectedTradeId()).thenReturn(10L);
        when(tradeHistoryRepository.findActivityRecordsAfterId(eq(10L), any(Pageable.class)))
                .thenReturn(List.of(clientTrade, staffTrade));

        service.projectInstrumentActivity();

        verify(projectionRepository).addExecution(LocalDate.of(2026, 11, 3), "AAPL", false);
        verify(projectionRepository).addExecution(LocalDate.of(2026, 11, 3), "GOOGL", true);
        verify(clientRepository).addExecution(LocalDate.of(2026, 11, 3), 7L, false);
        verify(clientRepository).addExecution(LocalDate.of(2026, 11, 3), 8L, true);
        verify(projectionRepository).advanceCheckpoint(12L);
    }

    @Test
    void groupsDailyCountsAndRanksInstrumentsByExecutions() {
        LocalDate firstDate = LocalDate.of(2026, 11, 3);
        when(projectionRepository.findTopSymbolsBetween(any(), any())).thenReturn(List.of(
                new DailyInstrumentActivity(firstDate, "AAPL", 2),
                new DailyInstrumentActivity(firstDate.plusDays(1), "AAPL", 1),
                new DailyInstrumentActivity(firstDate, "MSFT", 1)));

        AnalystAnalyticsService.InstrumentActivityResponse response = service.instrumentActivity(30);

        assertEquals(2, response.series().size());
        assertEquals("AAPL", response.series().get(0).symbol());
        assertEquals(3L, response.series().get(0).totalExecutions());
        assertEquals(2, response.series().get(0).points().size());
        assertEquals("MSFT", response.series().get(1).symbol());
        assertEquals(30, response.toExclusive().toEpochDay() - response.from().toEpochDay());
        verify(projectionRepository).findTopSymbolsBetween(response.from(), response.toExclusive());
    }

    @Test
    void ranksAllInstrumentsAndComparesWithThePreviousPeriod() {
        when(projectionRepository.findTotalsBetween(any(), any())).thenReturn(
                List.of(new SymbolTotal("AAPL", 3, 2, 1), new SymbolTotal("MSFT", 1, 1, 0)),
                List.of(new SymbolTotal("MSFT", 4, 4, 0), new SymbolTotal("NVDA", 2, 1, 1)));

        AnalystAnalyticsService.InstrumentRankingResponse response = service.instrumentRanking(7);

        assertEquals(4L, response.totalExecutions());
        assertEquals(7, response.toExclusive().toEpochDay() - response.from().toEpochDay());
        assertEquals(response.from().minusDays(7), response.previousFrom());
        AnalystAnalyticsService.RankedInstrument first = response.instruments().get(0);
        assertEquals(1, first.rank());
        assertEquals("AAPL", first.symbol());
        assertEquals(2L, first.buyCount());
        assertEquals(1L, first.sellCount());
        assertEquals(75.0, first.sharePercent());
        assertEquals(0L, first.previousExecutionCount());
        assertNull(first.previousRank());
        assertEquals(1, response.instruments().get(1).previousRank());
        assertEquals(4L, response.instruments().get(1).previousExecutionCount());
    }

    @Test
    void oneDayRangeCoversOnlyToday() {
        when(projectionRepository.findTopSymbolsBetween(any(), any())).thenReturn(List.of());

        AnalystAnalyticsService.InstrumentActivityResponse response = service.instrumentActivity(1);

        assertEquals(1, response.toExclusive().toEpochDay() - response.from().toEpochDay());
    }

    @Test
    void rejectsUnsupportedDateRanges() {
        assertThrows(ResponseStatusException.class, () -> service.instrumentActivity(31));
        assertThrows(ResponseStatusException.class, () -> service.instrumentRanking(90));
    }

    private static TradeActivityRecord trade(
            Long id, String symbol, String side, LocalDateTime executedAt) {
        TradeActivityRecord trade = mock(TradeActivityRecord.class);
        when(trade.getId()).thenReturn(id);
        when(trade.getUserId()).thenReturn(id == 11L ? 7L : 8L);
        when(trade.getSymbol()).thenReturn(symbol);
        when(trade.getSide()).thenReturn(side);
        when(trade.getExecutedAt()).thenReturn(executedAt);
        return trade;
    }

    @Test
    void ranksAssetClassesWithTopSymbolAndPreviousPeriod() {
        when(projectionRepository.findClassSymbolTotalsBetween(any(), any()))
                .thenReturn(List.of(
                        new ClassSymbolTotal("Equity", "AAPL", 4, 4, 0),
                        new ClassSymbolTotal("ETF", "VTI", 3, 2, 1),
                        new ClassSymbolTotal("Equity", "MSFT", 1, 1, 0)))
                .thenReturn(List.of(new ClassSymbolTotal("Equity", "AAPL", 2, 2, 0)));

        var response = service.instrumentClasses(30);

        assertEquals(8, response.totalExecutions());
        assertEquals("Equity", response.classes().get(0).assetClass());
        assertEquals(5, response.classes().get(0).executionCount());
        assertEquals(62.5, response.classes().get(0).sharePercent());
        assertEquals(2, response.classes().get(0).instrumentCount());
        assertEquals("AAPL", response.classes().get(0).topSymbol());
        assertEquals(2, response.classes().get(0).previousExecutionCount());
        assertEquals("ETF", response.classes().get(1).assetClass());
        assertEquals(0, response.classes().get(1).previousExecutionCount());
    }
}
