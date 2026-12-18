package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.isNull;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.kafka.OrderEvent;
import com.neueda.leap.kafka.OrderEventRecorder;
import org.mockito.ArgumentCaptor;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.TradeHistory;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.PortfolioSnapshotService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

class OrderServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountBalanceRepository accounts = mock(AccountBalanceRepository.class);
    private final PortfolioPositionRepository positions = mock(PortfolioPositionRepository.class);
    private final MarketQuoteRepository quotes = mock(MarketQuoteRepository.class);
    private final TradeHistoryRepository trades = mock(TradeHistoryRepository.class);
    private final OrderHistoryRepository orders = mock(OrderHistoryRepository.class);
    private final MarketHoursService marketHours = mock(MarketHoursService.class);
    private final OrderEventRecorder recorder = mock(OrderEventRecorder.class);
    private final PortfolioSnapshotService portfolioSnapshots = mock(PortfolioSnapshotService.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
        private final OrderService service = new OrderService(users, accounts, positions, quotes, trades, orders,
            mock(org.springframework.context.ApplicationEventPublisher.class), marketHours, recorder, portfolioSnapshots, companies);

    private User user;
    private AccountBalance account;
    private MarketQuote quote;

    @BeforeEach
    void setUp() {
        user = mock(User.class);
        when(user.getId()).thenReturn(42L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        account = new AccountBalance(42L, new BigDecimal("10000.0000"));
        when(accounts.findByUserIdForUpdate(42L)).thenReturn(Optional.of(account));
        quote = mock(MarketQuote.class);
        java.time.ZonedDateTime open = java.time.ZonedDateTime.now(MarketHoursService.MARKET_ZONE).plusDays(1);
        when(marketHours.nextTradingDay(any())).thenReturn(open.toLocalDate());
        when(marketHours.sessionFor(any())).thenReturn(
                new MarketHoursService.Session(open, open.plusHours(6), true, false));
        when(quote.getTradablePrice()).thenReturn(new BigDecimal("100.0000"));
        when(quotes.findById("AAPL")).thenReturn(Optional.of(quote));
        when(orders.save(any(OrderHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(trades.save(any(TradeHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void closedMarketBuyIsPersistedAsPendingWithoutChangingAccount() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 2);

        assertEquals("PENDING", result.status());
        assertEquals("The market is closed. Your order is scheduled to execute when the market reopens.", result.message());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(trades, never()).save(any());
        verify(orders).save(any(OrderHistory.class));
    }

    @Test
    void reopenedMarketExecutesPendingBuyAtCurrentQuote() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now());
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL")).thenReturn(Optional.empty());

        service.executePendingOrdersWhenMarketOpens();

        assertEquals("EXECUTED", pending.getStatus());
        assertEquals(new BigDecimal("9800.0000"), account.getCashBalance());
        verify(trades).save(any());
        verify(recorder).executed(eq(pending), isNull(), isNull());
        verify(portfolioSnapshots).record(eq(42L), eq(pending.getId()), any());
    }

    @Test
    void executedStockOrderSettlesOnTheNextTradingDay() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        java.time.LocalDate nextDay = java.time.LocalDate.now().plusDays(1);
        java.time.ZonedDateTime open = nextDay.atTime(9, 30).atZone(MarketHoursService.MARKET_ZONE);
        when(marketHours.nextTradingDay(any())).thenReturn(nextDay);
        when(marketHours.sessionFor(nextDay)).thenReturn(
                new MarketHoursService.Session(open, open.plusHours(6).plusMinutes(30), true, false));
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now());
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL")).thenReturn(Optional.empty());

        service.executePendingOrdersWhenMarketOpens();

        assertEquals(open.toLocalDateTime(), pending.getSettledAt());
        org.junit.jupiter.api.Assertions.assertFalse(pending.isSettled(open.toLocalDateTime().minusMinutes(1)));
        org.junit.jupiter.api.Assertions.assertTrue(pending.isSettled(open.toLocalDateTime()));
    }

    @Test
    void executedCryptoOrderSettlesImmediately() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        when(companies.findById("BTC")).thenReturn(Optional.of(
                new com.neueda.leap.model.Company("BTC", "Bitcoin", "CRYPTO", "Crypto")));
        when(quotes.findById("BTC")).thenReturn(Optional.of(quote));
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "BTC", new BigDecimal("1"),
                java.time.LocalDateTime.now());
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "BTC")).thenReturn(Optional.empty());

        service.executePendingOrdersWhenMarketOpens();

        assertEquals(pending.getExecutedAt(), pending.getSettledAt());
        org.junit.jupiter.api.Assertions.assertTrue(pending.isSettled(pending.getSettledAt()));
    }

    @Test
    void reopenedMarketFillsPendingBuyAtTheCurrentPriceNotThePlacementPrice() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now(), new BigDecimal("50.0000"));
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL")).thenReturn(Optional.empty());

        service.executePendingOrdersWhenMarketOpens();

        assertEquals(new BigDecimal("100.0000"), pending.getUnitPrice());
        assertEquals(new BigDecimal("9800.0000"), account.getCashBalance());
    }

    @Test
    void buyLimitWaitsUntilTheMarketIsAtOrBelowTheLimitAndFillsAtTheBetterQuote() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of());

        OrderService.OrderResult placed = service.placeOrder(
                "BUY", "alice", "AAPL", 2, "LIMIT", new BigDecimal("90.0000"), null);

        assertEquals("PENDING", placed.status());
        assertEquals("LIMIT", placed.orderType());
        assertEquals(new BigDecimal("90.0000"), placed.limitPrice());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now(), new BigDecimal("90.0000"), "LIMIT", new BigDecimal("90.0000"));
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of(pending));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL")).thenReturn(Optional.empty());

        when(quote.getTradablePrice()).thenReturn(new BigDecimal("91.0000"));
        service.executePendingOrdersWhenMarketOpens();
        assertEquals("PENDING", pending.getStatus());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());

        when(quote.getTradablePrice()).thenReturn(new BigDecimal("85.0000"));
        service.executePendingOrdersWhenMarketOpens();

        assertEquals("EXECUTED", pending.getStatus());
        assertEquals(new BigDecimal("85.0000"), pending.getUnitPrice());
        assertEquals(new BigDecimal("9830.0000"), account.getCashBalance());
    }

    @Test
    void sellLimitWaitsUntilTheMarketIsAtOrAboveTheLimit() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        owning("5");
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL"))
                .thenReturn(Optional.of(new PortfolioPosition(42L, "AAPL", new BigDecimal("5"), new BigDecimal("90"))));

        OrderService.OrderResult placed = service.placeOrder(
                "SELL", "alice", "AAPL", 2, "LIMIT", new BigDecimal("110.0000"), null);

        assertEquals("PENDING", placed.status());
        OrderHistory pending = OrderHistory.pending(42L, "SELL", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now(), new BigDecimal("110.0000"), "LIMIT", new BigDecimal("110.0000"));
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of(pending));
        when(quote.getTradablePrice()).thenReturn(new BigDecimal("110.0000"));

        service.executePendingOrdersWhenMarketOpens();

        assertEquals("EXECUTED", pending.getStatus());
        assertEquals(new BigDecimal("110.0000"), pending.getUnitPrice());
        assertEquals(new BigDecimal("10220.0000"), account.getCashBalance());
    }

    @Test
    void limitOrderRequiresAPositivePrice() {
        org.springframework.web.server.ResponseStatusException error =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.placeOrder("BUY", "alice", "AAPL", 1, "LIMIT", null, null));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void pendingBuyIsRejectedIfCashIsInsufficientAtReopen() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        account.debit(new BigDecimal("9900.0000"));
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now());
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));

        service.executePendingOrdersWhenMarketOpens();

        assertEquals("REJECTED", pending.getStatus());
        assertEquals("INSUFFICIENT_FUNDS", pending.getRejectionCode());
        verify(trades, never()).save(any());
    }

    private OrderHistory heldBuy(String quantity, String price) {
        return OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal(quantity),
                java.time.LocalDateTime.now(), new BigDecimal(price));
    }

    private OrderHistory heldSell(String quantity) {
        return OrderHistory.pending(42L, "SELL", "AAPL", new BigDecimal(quantity),
                java.time.LocalDateTime.now(), new BigDecimal("100.0000"));
    }

    private void owning(String quantity) {
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL"))
                .thenReturn(Optional.of(new PortfolioPosition(42L, "AAPL", new BigDecimal(quantity), new BigDecimal("90.0000"))));
    }

    @Test
    void closedMarketBuyIsRejectedWhenCashIsInsufficient() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 101);

        assertEquals("REJECTED", result.status());
        assertEquals("INSUFFICIENT_FUNDS", result.code());
    }

    @Test
    void openMarketFundedBuyExecutesAndMovesCashAndPosition() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        ArgumentCaptor<PortfolioPosition> saved = ArgumentCaptor.forClass(PortfolioPosition.class);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 100);

        assertEquals("EXECUTED", result.status());
        assertEquals(new BigDecimal("0.0000"), account.getCashBalance());
        verify(positions).save(saved.capture());
        assertEquals(0, new BigDecimal("100").compareTo(saved.getValue().getQuantity()));
    }

    @Test
    void openMarketBuyOfAlreadyHeldSymbolAddsToTheExistingPosition() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        PortfolioPosition held = new PortfolioPosition(42L, "AAPL", new BigDecimal("5"), new BigDecimal("10"));
        when(positions.findByUserIdAndSymbolForUpdate(42L, "AAPL")).thenReturn(Optional.of(held));

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 100);

        assertEquals("EXECUTED", result.status());
        verify(positions).save(held);
        assertEquals(0, new BigDecimal("105").compareTo(held.getQuantity()));
    }

    @Test
    void openMarketUnfundedBuyIsRejectedWithoutAnyMutation() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 101);

        assertEquals("REJECTED", result.status());
        assertEquals("INSUFFICIENT_FUNDS", result.code());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(positions, never()).save(any());
        verify(trades, never()).save(any());
    }

    @Test
    void closedMarketFundedBuyIsQueuedWithoutMovingCashOrPosition() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 100);

        assertEquals("PENDING", result.status());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(positions, never()).save(any());
        verify(trades, never()).save(any());
    }

    @Test
    void closedMarketUnfundedBuyIsRejectedAndNothingIsQueued() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 101);

        assertEquals("INSUFFICIENT_FUNDS", result.code());
        org.junit.jupiter.api.Assertions.assertNotEquals("PENDING", result.status());
        verify(positions, never()).save(any());
        verify(trades, never()).save(any());
    }

    @Test
    void queuedBuyIsRejectedAtExecutionWhenCashWasSpentMeanwhile() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);
        OrderService.OrderResult queued = service.placeOrder("BUY", "alice", "AAPL", 100);
        assertEquals("PENDING", queued.status());

        account.debit(new BigDecimal("500.0000"));
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        OrderHistory pending = heldBuy("100", "100.0000");
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));

        service.executePendingOrdersWhenMarketOpens();

        assertEquals("REJECTED", pending.getStatus());
        assertEquals(new BigDecimal("9500.0000"), account.getCashBalance());
        verify(trades, never()).save(any());
        verify(positions, never()).save(any());
    }

    @Test
    void closedMarketBuyCountsCashHeldByOtherPendingBuys() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of(heldBuy("90", "100.0000")));

        assertEquals("INSUFFICIENT_FUNDS", service.placeOrder("BUY", "alice", "AAPL", 11).code());
        assertEquals("PENDING", service.placeOrder("BUY", "alice", "AAPL", 10).status());
    }

    @Test
    void closedMarketSellIsRejectedWithoutShares() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        OrderService.OrderResult result = service.placeOrder("SELL", "alice", "AAPL", 1);

        assertEquals("REJECTED", result.status());
        assertEquals("INSUFFICIENT_SHARES", result.code());
    }

    @Test
    void closedMarketSellIsAcceptedWhenSharesAreOwned() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);
        owning("5");

        assertEquals("PENDING", service.placeOrder("SELL", "alice", "AAPL", 5).status());
    }

    @Test
    void closedMarketSellCountsSharesHeldByOtherPendingSells() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);
        owning("5");
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of(heldSell("4")));

        assertEquals("INSUFFICIENT_SHARES", service.placeOrder("SELL", "alice", "AAPL", 2).code());
        assertEquals("PENDING", service.placeOrder("SELL", "alice", "AAPL", 1).status());
    }

    @Test
    void closedMarketRejectionDoesNotChangeCashOrCreateTrade() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);

        service.placeOrder("BUY", "alice", "AAPL", 101);

        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(trades, never()).save(any());
    }

    @Test
    void scheduledOrderCanBeCancelled() {
        OrderHistory pending = heldBuy("2", "100.0000");
        when(orders.findByIdAndUserIdForUpdate(7L, 42L)).thenReturn(Optional.of(pending));

        OrderService.OrderRecord record = service.cancelOrder("alice", 7L);

        assertEquals("CANCELLED", record.status());
        assertEquals("CANCELLED", pending.getStatus());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
    }

    @Test
    void cancelledOrderNoLongerHoldsCash() {
        when(marketHours.isMarketOpenNow()).thenReturn(false);
        OrderHistory held = heldBuy("90", "100.0000");
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of(held));
        assertEquals("INSUFFICIENT_FUNDS", service.placeOrder("BUY", "alice", "AAPL", 11).code());

        when(orders.findByIdAndUserIdForUpdate(7L, 42L)).thenReturn(Optional.of(held));
        service.cancelOrder("alice", 7L);
        when(orders.findByUserIdAndStatus(42L, "PENDING")).thenReturn(List.of());

        assertEquals("PENDING", service.placeOrder("BUY", "alice", "AAPL", 11).status());
    }

    @Test
    void filledOrderCannotBeCancelled() {
        OrderHistory filled = OrderHistory.executed(42L, "BUY", "AAPL", new BigDecimal("1"),
                new BigDecimal("100.0000"), new BigDecimal("100.0000"),
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
        when(orders.findByIdAndUserIdForUpdate(7L, 42L)).thenReturn(Optional.of(filled));

        org.springframework.web.server.ResponseStatusException error = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> service.cancelOrder("alice", 7L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
        assertEquals("EXECUTED", filled.getStatus());
    }

    @Test
    void cancellingAnotherUsersOrderIsNotFound() {
        when(orders.findByIdAndUserIdForUpdate(7L, 42L)).thenReturn(Optional.empty());

        org.springframework.web.server.ResponseStatusException error = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> service.cancelOrder("alice", 7L));

        assertEquals(org.springframework.http.HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    private OrderHistory executedBuy(String clientOrderId) {
        OrderHistory filled = OrderHistory.executed(42L, "BUY", "AAPL", new BigDecimal("2"),
                new BigDecimal("100.0000"), new BigDecimal("200.0000"),
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
        filled.assignClientOrderId(clientOrderId);
        return filled;
    }

    @Test
    void openMarketFillStoresTheClientOrderIdAndRecordsPlacedAndFilled() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 2, "c-1");

        assertEquals("EXECUTED", result.status());
        assertEquals(false, result.replayed());
        assertEquals(new BigDecimal("9800.0000"), account.getCashBalance());
        ArgumentCaptor<OrderHistory> saved = ArgumentCaptor.forClass(OrderHistory.class);
        verify(orders).save(saved.capture());
        assertEquals("c-1", saved.getValue().getClientOrderId());
        verify(recorder).placed(any(), eq("c-1"), eq(saved.getValue()), eq(OrderEvent.ORIGIN_PLACEMENT));
        verify(recorder).executed(eq(saved.getValue()), eq("c-1"), any());
        verify(portfolioSnapshots).record(eq(42L), eq(saved.getValue().getId()), any());
    }

    @Test
    void repeatedClientOrderIdReplaysTheStoredOutcomeWithoutTrading() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        when(orders.findByUserIdAndClientOrderId(42L, "c-1")).thenReturn(Optional.of(executedBuy("c-1")));

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 2, "c-1");

        assertEquals("EXECUTED", result.status());
        assertEquals(true, result.replayed());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(orders, never()).save(any());
        verify(trades, never()).save(any());
        verify(recorder, never()).placed(any(), any(), any(), any());
        verify(recorder, never()).executed(any(), any(), any());
    }

    @Test
    void lookupByClientOrderIdReturnsTheCommittedOutcomeWithoutTrading() {
        when(orders.findByUserIdAndClientOrderId(42L, "c-1")).thenReturn(Optional.of(executedBuy("c-1")));

        OrderService.OrderResult result = service.findByClientOrderId("alice", "c-1").orElseThrow();

        assertEquals("EXECUTED", result.status());
        assertEquals(new BigDecimal("10000.0000"), account.getCashBalance());
        verify(orders, never()).save(any());
    }

    @Test
    void lookupByUnknownClientOrderIdIsEmpty() {
        assertEquals(Optional.empty(), service.findByClientOrderId("alice", "missing"));
    }

    @Test
    void clientOrderIdReusedForADifferentOrderIsAConflict() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        when(orders.findByUserIdAndClientOrderId(42L, "c-1")).thenReturn(Optional.of(executedBuy("c-1")));

        org.springframework.web.server.ResponseStatusException error = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.placeOrder("BUY", "alice", "AAPL", 5, "c-1"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void rejectedOrderDoesNotKeepTheClientOrderIdSoItCanBeRetried() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);

        OrderService.OrderResult result = service.placeOrder("BUY", "alice", "AAPL", 101, "c-9");

        assertEquals("INSUFFICIENT_FUNDS", result.code());
        ArgumentCaptor<OrderHistory> saved = ArgumentCaptor.forClass(OrderHistory.class);
        verify(orders).save(saved.capture());
        org.junit.jupiter.api.Assertions.assertNull(saved.getValue().getClientOrderId());
        verify(recorder).rejected(any(), eq("c-9"), eq(saved.getValue()), eq(OrderEvent.ORIGIN_PLACEMENT));
    }

    @Test
    void scheduledFillIsRecordedWithTheScheduledOrigin() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now());
        pending.assignClientOrderId("c-5");
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));

        service.executePendingOrdersWhenMarketOpens();

        verify(recorder).executed(eq(pending), eq("c-5"), any());
    }

    @Test
    void scheduledRejectionIsRecordedWithTheScheduledOrigin() {
        when(marketHours.isMarketOpenNow()).thenReturn(true);
        account.debit(new BigDecimal("9900.0000"));
        OrderHistory pending = OrderHistory.pending(42L, "BUY", "AAPL", new BigDecimal("2"),
                java.time.LocalDateTime.now());
        when(orders.findByStatusForUpdate(eq("PENDING"), any(Pageable.class))).thenReturn(List.of(pending));

        service.executePendingOrdersWhenMarketOpens();

        verify(recorder).rejected(any(), any(), eq(pending), eq(OrderEvent.ORIGIN_SCHEDULED));
    }
}
