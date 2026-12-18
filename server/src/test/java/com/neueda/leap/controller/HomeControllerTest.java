package com.neueda.leap.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.fauxnance.VisibleSymbols;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.AccountValueHistoryRepository;
import com.neueda.leap.repository.IntradayAccountValueHistoryRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.repository.WatchlistSymbolRepository;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.service.WeeklyAccountValueService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

class HomeControllerTest {

    private UserRepository userRepository;
    private AccountBalanceRepository accountBalanceRepository;
    private PortfolioPositionRepository positionRepository;
    private WatchlistSymbolRepository watchlistRepository;
    private MarketQuoteRepository marketQuoteRepository;
    private AccountValueHistoryRepository accountValueHistoryRepository;
    private IntradayAccountValueHistoryRepository intradayHistoryRepository;
    private TradeHistoryRepository tradeHistoryRepository;
    private WeeklyAccountValueService weeklyAccountValueService;
    private HomeController controller;
    private Authentication authentication;
    private User user;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        accountBalanceRepository = mock(AccountBalanceRepository.class);
        positionRepository = mock(PortfolioPositionRepository.class);
        watchlistRepository = mock(WatchlistSymbolRepository.class);
        marketQuoteRepository = mock(MarketQuoteRepository.class);
        accountValueHistoryRepository = mock(AccountValueHistoryRepository.class);
        intradayHistoryRepository = mock(IntradayAccountValueHistoryRepository.class);
        tradeHistoryRepository = mock(TradeHistoryRepository.class);
        weeklyAccountValueService = mock(WeeklyAccountValueService.class);
        user = mock(User.class);
        authentication = mock(Authentication.class);

        when(authentication.getName()).thenReturn("alice");
        when(user.getId()).thenReturn(7L);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(accountBalanceRepository.findById(7L)).thenReturn(Optional.empty());
        when(positionRepository.findAllByUserId(7L)).thenReturn(List.of());
        when(watchlistRepository.findAllByUserIdOrderById(7L)).thenReturn(List.of());
        when(marketQuoteRepository.findAllBySymbolIn(anySet())).thenReturn(List.of());
        when(tradeHistoryRepository.findTop10ByUserIdOrderByExecutedAtDesc(7L)).thenReturn(List.of());

        controller = new HomeController(
                userRepository,
                accountBalanceRepository,
                positionRepository,
                watchlistRepository,
                marketQuoteRepository,
                accountValueHistoryRepository,
                intradayHistoryRepository,
                tradeHistoryRepository,
                new MarketHoursService(java.time.Clock.systemUTC()),
                weeklyAccountValueService,
                mock(VisibleSymbols.class));
    }

    @Test
    void compactHomeOmitsChartSeriesAndSkipsHistoryQueries() {
        HomeController.HomeResponse response = controller.home(authentication, false, 5);

        assertTrue(response.accountValueHistory().isEmpty());
        assertTrue(response.intradayAccountValueHistory().isEmpty());
        assertTrue(response.weeklyAccountValueHistory().isEmpty());
        assertTrue(response.weeklySessions().isEmpty());
        verify(accountValueHistoryRepository, never()).findTop90ByUserIdOrderByRecordedAtDesc(7L);
        verify(intradayHistoryRepository, never()).findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(weeklyAccountValueService, never()).weeklyHistory(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void chartHistoryReturnsOnlyTheRequestedDailySeries() {
        when(accountValueHistoryRepository.findTop90ByUserIdOrderByRecordedAtDesc(7L)).thenReturn(List.of());

        HomeController.ChartHistoryResponse response = controller.chartHistory(authentication, "1M");

        assertEquals("1M", response.range());
        assertTrue(response.points().isEmpty());
        assertTrue(response.sessions().isEmpty());
        verify(accountValueHistoryRepository).findTop90ByUserIdOrderByRecordedAtDesc(7L);
        verify(intradayHistoryRepository, never()).findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void homeRespectsPositionLimitAndReportsWhenMoreExist() {
        List<PortfolioPosition> positions = java.util.stream.IntStream.range(0, 6)
                .mapToObj(index -> {
                    PortfolioPosition position = mock(PortfolioPosition.class);
                    when(position.getId()).thenReturn((long) index);
                    when(position.getSymbol()).thenReturn("STK" + index);
                    when(position.getQuantity()).thenReturn(BigDecimal.ONE);
                    when(position.getAveragePrice()).thenReturn(BigDecimal.TEN);
                    return position;
                })
                .toList();
        when(positionRepository.findAllByUserId(7L)).thenReturn(positions);

        HomeController.HomeResponse response = controller.home(authentication, false, 3);

        assertEquals(3, response.currentPositions().size());
        assertTrue(response.positionsTruncated());
    }
}
