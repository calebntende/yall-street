package com.neueda.leap.assistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.neueda.leap.assistant.EntityExtractor.Entities;
import com.neueda.leap.assistant.IntentClassifier.Intent;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.Company;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.PortfolioSnapshot;
import com.neueda.leap.model.PortfolioSnapshotPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotRepository;
import com.neueda.leap.service.MarketDataProvider;
import com.neueda.leap.service.MarketDataProvider.Point;
import com.neueda.leap.service.MarketIndicesService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AssistantTest {

    private final AccountBalanceRepository balances = mock(AccountBalanceRepository.class);
    private final PortfolioPositionRepository positions = mock(PortfolioPositionRepository.class);
    private final OrderHistoryRepository orders = mock(OrderHistoryRepository.class);
    private final PortfolioSnapshotRepository snapshots = mock(PortfolioSnapshotRepository.class);
    private final PortfolioSnapshotPositionRepository snapshotPositions = mock(PortfolioSnapshotPositionRepository.class);
    private final MarketQuoteRepository quotes = mock(MarketQuoteRepository.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final MarketDataProvider provider = mock(MarketDataProvider.class);
    private final User user = mock(User.class);
    private final EntityExtractor extractor = new EntityExtractor(quotes, companies);
    private final IntentClassifier classifier = new IntentClassifier();
    private List<QueryHandler> handlers;
    private QueryDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        when(user.getId()).thenReturn(7L);
        Company apple = mock(Company.class);
        when(apple.getSymbol()).thenReturn("AAPL");
        when(apple.getName()).thenReturn("Apple Inc.");
        when(companies.findAll()).thenReturn(List.of(apple));
        FinancialData data = new FinancialData(balances, positions, quotes, companies, provider, mock(MarketIndicesService.class), Clock.systemUTC());
        PortfolioChangesService changes = new PortfolioChangesService(
                balances, positions, quotes, orders, snapshots, snapshotPositions);
        handlers = List.of(new QueryHandlers.PortfolioPerformance(data), new QueryHandlers.PortfolioChanges(changes),
                new QueryHandlers.BenchmarkComparison(data),
                new QueryHandlers.BestWorstHoldings(data), new QueryHandlers.AllocationConcentration(data), new QueryHandlers.StockHistory(data),
                new QueryHandlers.StockComparison(data), new QueryHandlers.Terminology());
        dispatcher = new QueryDispatcher(extractor, classifier, new ResponseGenerator(), handlers, Clock.systemUTC());
    }

    private MarketQuote quote(String symbol, String price, String open) {
        MarketQuote q = mock(MarketQuote.class);
        when(q.getSymbol()).thenReturn(symbol);
        when(q.getCurrentPrice()).thenReturn(new BigDecimal(price));
        when(q.getSessionOpenPrice()).thenReturn(new BigDecimal(open));
        when(q.getDailyChangePercent()).thenReturn(new BigDecimal("1.50"));
        when(q.getPriceAsOf()).thenReturn(LocalDateTime.now());
        when(q.getSource()).thenReturn(MarketQuote.SOURCE_REAL);
        when(quotes.findById(symbol)).thenReturn(Optional.of(q));
        when(quotes.existsById(symbol)).thenReturn(true);
        return q;
    }

    private static List<Point> prices(double... values) {
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) out.add(new Point("2026-01-%02dT16:00:00-05:00".formatted(i + 1), BigDecimal.valueOf(values[i])));
        return out;
    }

    private void holdings() {
        AccountBalance balance = mock(AccountBalance.class);
        when(balance.getCashBalance()).thenReturn(new BigDecimal("500"));
        when(balances.findById(7L)).thenReturn(Optional.of(balance));
        MarketQuote a = quote("AAPL", "100", "98");
        MarketQuote m = quote("MSFT", "50", "51");
        when(positions.findAllByUserId(7L)).thenReturn(List.of(new PortfolioPosition(7L, "AAPL", new BigDecimal("10"), new BigDecimal("90")),
                new PortfolioPosition(7L, "MSFT", new BigDecimal("10"), new BigDecimal("60"))));
        when(quotes.findAllBySymbolIn(any())).thenReturn(List.of(a, m));
    }

    @Test
    void classifiesQuestionsAndToleratesTypos() {
        quote("AAPL", "1", "1");
        quote("MSFT", "1", "1");
        record Case(String question, Intent expected) {}
        for (Case c : List.of(new Case("How is my portfolio performing?", Intent.PORTFOLIO_PERFORMANCE),
                new Case("What changed in my portfolio since my last transaction?", Intent.PORTFOLIO_CHANGES),
                new Case("What are my best and worst holdings", Intent.BEST_WORST), new Case("how concentrated is my portfolio", Intent.ALLOCATION),
                new Case("Am I beating the S&P 500?", Intent.BENCHMARK_COMPARISON), new Case("How has AAPL done over 1 year?", Intent.STOCK_HISTORY),
                new Case("Compare AAPL and MSFT", Intent.STOCK_COMPARISON), new Case("what is volatility?", Intent.GLOSSARY),
                new Case("whats my portfollio worth", Intent.PORTFOLIO_PERFORMANCE), new Case("tell me a joke", Intent.UNKNOWN))) {
            assertEquals(c.expected(), classifier.classify(c.question(), extractor.extract(c.question())).intent(), c.question());
        }
    }

    @Test
    void portfolioChangesCompareCurrentAccountWithTheLastTransactionSnapshot() {
        holdings();
        OrderHistory order = mock(OrderHistory.class);
        when(order.getId()).thenReturn(12L);
        when(order.getSide()).thenReturn("BUY");
        when(order.getQuantity()).thenReturn(new BigDecimal("2"));
        when(order.getSymbol()).thenReturn("AAPL");
        when(order.getUnitPrice()).thenReturn(new BigDecimal("90"));
        when(order.getExecutedAt()).thenReturn(LocalDateTime.parse("2026-01-05T10:00:00"));
        when(orders.findTopByUserIdAndStatusOrderByExecutedAtDescIdDesc(7L, "EXECUTED")).thenReturn(Optional.of(order));

        PortfolioSnapshot snapshot = mock(PortfolioSnapshot.class);
        when(snapshot.getId()).thenReturn(30L);
        when(snapshot.getCashBalance()).thenReturn(new BigDecimal("700"));
        when(snapshot.getEquityValue()).thenReturn(new BigDecimal("1220"));
        when(snapshot.getTotalAccountValue()).thenReturn(new BigDecimal("1920"));
        when(snapshot.getRecordedAt()).thenReturn(LocalDateTime.parse("2026-01-05T10:00:00"));
        when(snapshots.findByUserIdAndOrderId(7L, 12L)).thenReturn(Optional.of(snapshot));
        when(snapshotPositions.findAllBySnapshotId(30L)).thenReturn(List.of(
                new PortfolioSnapshotPosition(30L, "AAPL", new BigDecimal("8"), new BigDecimal("720")),
                new PortfolioSnapshotPosition(30L, "MSFT", new BigDecimal("10"), new BigDecimal("500"))));

        var reply = dispatcher.query("What changed in my portfolio since my last transaction?", user);

        assertEquals(Intent.PORTFOLIO_CHANGES.name(), reply.intent());
        assertTrue(reply.answer().contains("account value is up $80.00"), reply.answer());
        assertTrue(reply.answer().contains("Cash changed down $200.00"), reply.answer());
        assertTrue(reply.answer().contains("AAPL +2 shares, value up $280.00"), reply.answer());
        assertEquals("bar", reply.chart().type());
    }

    @Test
    void portfolioChangesExplainWhenTheLastTransactionHasNoSnapshot() {
        OrderHistory order = mock(OrderHistory.class);
        when(order.getId()).thenReturn(12L);
        when(orders.findTopByUserIdAndStatusOrderByExecutedAtDescIdDesc(7L, "EXECUTED")).thenReturn(Optional.of(order));

        var reply = dispatcher.query("What changed in my portfolio since my last transaction?", user);

        assertTrue(reply.answer().contains("don't have a saved portfolio snapshot"), reply.answer());
        assertNull(reply.chart());
        verifyNoInteractions(positions);
    }

    @Test
    void extractsSymbolsBenchmarksAndRanges() {
        quote("AAPL", "1", "1");
        Entities names = extractor.extract("how is aplle doing against the nasdaq over 6 months?");
        assertEquals(List.of("AAPL"), names.symbols());
        assertEquals("QQQ", names.benchmark().proxy());
        assertEquals("1Y", names.range());
        assertTrue(names.approximate());
        Entities exact = extractor.extract("$AAPL last 3 months");
        assertEquals(List.of("AAPL"), exact.symbols());
        assertEquals("3M", exact.range());
        assertFalse(exact.approximate());
        assertEquals("1M", extractor.extract("AAPL price").range());
    }

    @Test
    void portfolioAnswersUseOnlyTheAuthenticatedUsersDataAndJavaMath() {
        holdings();
        var reply = dispatcher.query("How concentrated is my portfolio?", user);
        // Account value is 1000 + 500 + 500 cash, so AAPL is 50% and cash 25%.
        assertTrue(reply.answer().contains("AAPL 50.00%"), reply.answer());
        assertTrue(reply.answer().contains("Cash is 25.00%"), reply.answer());
        assertEquals("ALLOCATION", reply.intent());
        assertEquals("bar", reply.chart().type());
        assertNotNull(reply.generatedAt());
        assertFalse(reply.followUps().isEmpty());
        verify(positions).findAllByUserId(7L);
        verify(positions, never()).findAllByUserId(99L);

        var best = dispatcher.query("Which holding is my best and worst?", user);
        assertTrue(best.answer().contains("best holding is AAPL (+11.11%)"), best.answer());
        assertTrue(best.answer().contains("worst is MSFT (-16.67%)"), best.answer());
    }

    @Test
    void followUpQuestionsReuseTheEarlierTopicAndRange() {
        holdings();
        when(provider.history("AAPL", "1M")).thenReturn(Optional.of(prices(10, 11, 12)));
        when(provider.history("MSFT", "1Y")).thenReturn(Optional.of(prices(50, 45, 55)));
        assertEquals("STOCK_HISTORY", dispatcher.query("How has AAPL done?", user).intent());
        var follow = dispatcher.query("what about MSFT over 1 year?", user);
        assertEquals("STOCK_HISTORY", follow.intent());
        assertTrue(follow.answer().contains("MSFT"), follow.answer());
        assertTrue(follow.answer().contains("Over 1Y"), follow.answer());
        assertTrue(follow.answer().contains("+10.00%"), follow.answer());
    }

    @Test
    void unsupportedMissingAndEmptyCasesNeverFabricate() {
        var unsupported = dispatcher.query("Should I buy Bitcoin tomorrow?", user);
        assertEquals("UNKNOWN", unsupported.intent());
        assertEquals(ResponseGenerator.UNSUPPORTED, unsupported.answer());
        assertNull(unsupported.chart());
        verifyNoInteractions(positions, provider);

        quote("AAPL", "100", "98");
        when(provider.history("AAPL", "1M")).thenReturn(Optional.empty());
        assertTrue(dispatcher.query("AAPL price history", user).answer().contains("No price history"));

        when(positions.findAllByUserId(7L)).thenReturn(List.of());
        when(balances.findById(7L)).thenReturn(Optional.empty());
        assertTrue(dispatcher.query("What are my best holdings?", user).answer().contains("don't hold any positions"));
    }

    @Test
    void explainsTerminology() {
        var reply = dispatcher.query("What does diversification mean?", user);
        assertEquals("GLOSSARY", reply.intent());
        assertTrue(reply.answer().startsWith("Diversification:"), reply.answer());
        verifyNoInteractions(positions, provider);
    }

    @Test
    void pythonClassificationIsOnlyUsedWhenJavaCannotClassify() {
        holdings();
        PythonInsightsClient python = mock(PythonInsightsClient.class);
        when(python.classifyIntent("cash percentage"))
                .thenReturn(Optional.of(new PythonInsightsClient.Classification(Intent.ALLOCATION, 0.86)));
        dispatcher = new QueryDispatcher(extractor, classifier, new ResponseGenerator(), handlers, Clock.systemUTC(), python);

        var reply = dispatcher.query("cash percentage", user);

        assertEquals("ALLOCATION", reply.intent());
        verify(python).classifyIntent("cash percentage");
        verify(positions).findAllByUserId(7L);
    }
}
