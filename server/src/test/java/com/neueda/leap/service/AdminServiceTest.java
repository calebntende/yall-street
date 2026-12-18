package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.Role;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.TradeHistory;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AdminServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final OrderHistoryRepository orderHistory = mock(OrderHistoryRepository.class);
    private final TradeHistoryRepository tradeHistory = mock(TradeHistoryRepository.class);
    private final OrderService orders = mock(OrderService.class);
    private final AccountBalanceRepository accounts = mock(AccountBalanceRepository.class);
    private final AdminService service = new AdminService(users, orderHistory, accounts, tradeHistory, orders);

    @Test
    void disablingClientAccountMarksItDisabled() {
        User alice = mock(User.class);
        AccountBalance account = new AccountBalance(7L, BigDecimal.TEN);
        when(alice.getId()).thenReturn(7L);
        when(alice.getUsername()).thenReturn("alice");
        when(users.findByUsernameAndRoleIn("alice", List.of(Role.CLIENT, Role.TRADING_OPS)))
                .thenReturn(Optional.of(alice));
        when(accounts.findByUserIdForUpdate(7L)).thenReturn(Optional.of(account));
        when(accounts.save(account)).thenReturn(account);

        AdminService.ClientAccount result = service.setClientAccountDisabled("alice", true);

        assertEquals("DISABLED", result.status());
        assertEquals(true, account.isDisabled());
    }

    @Test
    void dashboardMetricsCompareTodayWithThePreviousCalendarDay() {
        LocalDateTime todayStart = LocalDate.now(MarketHoursService.MARKET_ZONE).atStartOfDay();
        LocalDateTime tomorrowStart = todayStart.plusDays(1);
        LocalDateTime yesterdayStart = todayStart.minusDays(1);
        when(users.countByRoleIn(List.of(Role.CLIENT, Role.TRADING_OPS))).thenReturn(8L);
        when(users.countByRoleInAndCreatedAtBefore(List.of(Role.CLIENT, Role.TRADING_OPS), todayStart)).thenReturn(7L);
        when(orderHistory.countBySubmittedAtGreaterThanEqualAndSubmittedAtLessThan(todayStart, tomorrowStart))
                .thenReturn(6L);
        when(orderHistory.countBySubmittedAtGreaterThanEqualAndSubmittedAtLessThan(yesterdayStart, todayStart))
                .thenReturn(3L);
        when(orderHistory.sumExecutedTotalValueBetween(todayStart, tomorrowStart))
                .thenReturn(new BigDecimal("125.50"));
        when(orderHistory.sumExecutedTotalValueBetween(yesterdayStart, todayStart))
                .thenReturn(new BigDecimal("100.00"));

        AdminService.DashboardMetrics metrics = service.getDashboardMetrics();

        assertEquals(8L, metrics.activeUsers());
        assertEquals(7L, metrics.activeUsersYesterday());
        assertEquals(6L, metrics.ordersToday());
        assertEquals(3L, metrics.ordersYesterday());
        assertEquals(new BigDecimal("125.50"), metrics.tradingVolumeToday());
        assertEquals(new BigDecimal("100.00"), metrics.tradingVolumeYesterday());
    }

    @Test
    void volumeHistoryBucketsExecutedOrdersByHourForToday() {
        LocalDateTime todayStart = LocalDate.now(MarketHoursService.MARKET_ZONE).atStartOfDay();
        OrderHistory first = mock(OrderHistory.class);
        when(first.getExecutedAt()).thenReturn(todayStart.plusHours(9).plusMinutes(5));
        when(first.getTotalValue()).thenReturn(new BigDecimal("100.00"));
        OrderHistory second = mock(OrderHistory.class);
        when(second.getExecutedAt()).thenReturn(todayStart.plusHours(9).plusMinutes(50));
        when(second.getTotalValue()).thenReturn(new BigDecimal("25.50"));
        when(orderHistory.findExecutedBetween(todayStart, todayStart.plusDays(1))).thenReturn(List.of(first, second));

        List<AdminService.VolumePoint> points = service.getVolumeHistory("1d");

        assertEquals(24, points.size());
        assertEquals(new BigDecimal("125.50"), points.get(9).volume());
        assertEquals(BigDecimal.ZERO, points.get(10).volume());
    }

    @Test
    void alertsListRejectedAndStuckPendingOrdersNewestFirst() {
        LocalDateTime now = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
        OrderHistory rejected = mock(OrderHistory.class);
        when(rejected.getUserId()).thenReturn(1L);
        when(rejected.getSide()).thenReturn("BUY");
        when(rejected.getSymbol()).thenReturn("AAPL");
        when(rejected.getRejectionReason()).thenReturn("Insufficient funds");
        when(rejected.getSubmittedAt()).thenReturn(now.minusMinutes(1));
        OrderHistory stuck = mock(OrderHistory.class);
        when(stuck.getUserId()).thenReturn(1L);
        when(stuck.getSide()).thenReturn("SELL");
        when(stuck.getSymbol()).thenReturn("MSFT");
        when(stuck.getSubmittedAt()).thenReturn(now.minusMinutes(30));
        User alice = mock(User.class);
        when(alice.getId()).thenReturn(1L);
        when(alice.getUsername()).thenReturn("alice");
        when(orderHistory.findTop20ByStatusAndSubmittedAtGreaterThanEqualOrderBySubmittedAtDesc(
                org.mockito.ArgumentMatchers.eq("REJECTED"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(rejected));
        when(orderHistory.findTop20ByStatusAndSubmittedAtBetweenOrderBySubmittedAtDesc(
                org.mockito.ArgumentMatchers.eq("PENDING"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of(stuck));
        when(users.findAllById(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(alice));

        List<AdminService.AdminAlert> alerts = service.getAlerts();

        assertEquals(2, alerts.size());
        assertEquals("Order rejected", alerts.get(0).title());
        assertEquals("alice · BUY AAPL · Insufficient funds", alerts.get(0).detail());
        assertEquals("CRITICAL", alerts.get(1).severity());
    }

    @Test
    void recentTradeHistoryReturnsOnlyPersistedExecutionsWithAccountIdentifiers() {
        TradeHistory trade = mock(TradeHistory.class);
        LocalDateTime executedAt = LocalDateTime.of(2026, 12, 3, 10, 0);
        when(trade.getId()).thenReturn(15L);
        when(trade.getUserId()).thenReturn(42L);
        when(trade.getSide()).thenReturn("SELL");
        when(trade.getSymbol()).thenReturn("NVDA");
        when(trade.getQuantity()).thenReturn(new BigDecimal("3"));
        when(trade.getUnitPrice()).thenReturn(new BigDecimal("120.00"));
        when(trade.getTotalValue()).thenReturn(new BigDecimal("360.00"));
        when(trade.getExecutedAt()).thenReturn(executedAt);
        when(tradeHistory.findTop50ByOrderByExecutedAtDesc()).thenReturn(List.of(trade));

        List<AdminService.AdminTrade> recent = service.getRecentTrades();

        assertEquals(List.of(new AdminService.AdminTrade(15L, null, 42L, 42L, "SELL", "NVDA",
                new BigDecimal("3"), new BigDecimal("120.00"), new BigDecimal("360.00"),
                "USD", executedAt.atZone(MarketHoursService.MARKET_ZONE).toInstant(), "EXECUTED", null,
                "MARKET", null)), recent);
    }

    @Test
    void recentTradesIncludeTheirLimitOrderDetails() {
        TradeHistory trade = mock(TradeHistory.class);
        LocalDateTime executedAt = LocalDateTime.of(2026, 12, 3, 10, 0);
        when(trade.getId()).thenReturn(15L);
        when(trade.getUserId()).thenReturn(42L);
        when(trade.getSide()).thenReturn("BUY");
        when(trade.getSymbol()).thenReturn("AAPL");
        when(trade.getQuantity()).thenReturn(BigDecimal.ONE);
        when(trade.getUnitPrice()).thenReturn(new BigDecimal("95.00"));
        when(trade.getTotalValue()).thenReturn(new BigDecimal("95.00"));
        when(trade.getExecutedAt()).thenReturn(executedAt);
        when(tradeHistory.findTop50ByOrderByExecutedAtDesc()).thenReturn(List.of(trade));
        OrderHistory order = mock(OrderHistory.class);
        when(order.getId()).thenReturn(23L);
        when(order.getUserId()).thenReturn(42L);
        when(order.getSymbol()).thenReturn("AAPL");
        when(order.getSide()).thenReturn("BUY");
        when(order.getExecutedAt()).thenReturn(executedAt);
        when(order.getOrderType()).thenReturn("LIMIT");
        when(order.getLimitPrice()).thenReturn(new BigDecimal("100.00"));
        when(orderHistory.findExecutedBetween(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(order));

        AdminService.AdminTrade recent = service.getRecentTrades().get(0);

        assertEquals("LIMIT", recent.orderType());
        assertEquals(new BigDecimal("100.00"), recent.limitPrice());
        assertEquals(23L, recent.orderId());
    }

    @Test
    void openLimitOrdersIncludeOnlyClientOwnedPendingOrders() {
        LocalDateTime submittedAt = LocalDateTime.of(2026, 12, 3, 9, 0);
        OrderHistory clientOrder = mock(OrderHistory.class);
        when(clientOrder.getId()).thenReturn(12L);
        when(clientOrder.getUserId()).thenReturn(42L);
        when(clientOrder.getSide()).thenReturn("BUY");
        when(clientOrder.getSymbol()).thenReturn("AAPL");
        when(clientOrder.getQuantity()).thenReturn(new BigDecimal("2"));
        when(clientOrder.getLimitPrice()).thenReturn(new BigDecimal("95.00"));
        when(clientOrder.getStatus()).thenReturn("PENDING");
        when(clientOrder.getSubmittedAt()).thenReturn(submittedAt);
        OrderHistory adminOrder = mock(OrderHistory.class);
        when(adminOrder.getUserId()).thenReturn(99L);
        when(orderHistory.findTop50ByOrderTypeAndStatusOrderBySubmittedAtDescIdDesc("LIMIT", "PENDING"))
                .thenReturn(List.of(clientOrder, adminOrder));
        User alice = mock(User.class);
        when(alice.getId()).thenReturn(42L);
        when(alice.getUsername()).thenReturn("alice");
        when(alice.getRole()).thenReturn(Role.CLIENT);
        User admin = mock(User.class);
        when(admin.getId()).thenReturn(99L);
        when(admin.getRole()).thenReturn(Role.ADMIN);
        when(users.findAllById(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(alice, admin));

        List<AdminService.AdminLimitOrder> result = service.getOpenLimitOrders();

        assertEquals(List.of(new AdminService.AdminLimitOrder("alice", 12L, "BUY", "AAPL",
                new BigDecimal("2"), new BigDecimal("95.00"), "PENDING", submittedAt)), result);
    }

    @Test
    void recentTradesReportSettledOnceTheirOrderHasSettled() {
        TradeHistory trade = mock(TradeHistory.class);
        LocalDateTime executedAt = LocalDateTime.of(2026, 12, 3, 10, 0);
        when(trade.getId()).thenReturn(15L);
        when(trade.getUserId()).thenReturn(42L);
        when(trade.getSide()).thenReturn("BUY");
        when(trade.getSymbol()).thenReturn("AAPL");
        when(trade.getQuantity()).thenReturn(BigDecimal.ONE);
        when(trade.getUnitPrice()).thenReturn(BigDecimal.TEN);
        when(trade.getTotalValue()).thenReturn(BigDecimal.TEN);
        when(trade.getExecutedAt()).thenReturn(executedAt);
        when(tradeHistory.findTop50ByOrderByExecutedAtDesc()).thenReturn(List.of(trade));
        OrderHistory order = OrderHistory.executed(42L, "BUY", "AAPL", BigDecimal.ONE, BigDecimal.TEN,
                BigDecimal.TEN, executedAt, executedAt);
        order.assignSettledAt(executedAt.plusDays(1));
        when(orderHistory.findExecutedBetween(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(order));

        assertEquals("SETTLED", service.getRecentTrades().get(0).status());
    }

    @Test
    void volumeHistoryRejectsUnknownRanges() {
        assertThrows(ResponseStatusException.class, () -> service.getVolumeHistory("5Y"));
    }

    @Test
    void clientSearchTrimsPrefixAndReturnsOnlyClientUsernames() {
        User alice = new User("alice", "alice@example.com", "hash");
        List<Role> allowedRoles = List.of(Role.CLIENT, Role.TRADING_OPS);
        when(users.findTop10ByRoleInAndUsernameStartingWithIgnoreCaseOrderByUsernameAsc(allowedRoles, "ali"))
                .thenReturn(List.of(alice));

        List<AdminService.ClientResult> results = service.searchClients(" ali ");

        assertEquals(List.of(new AdminService.ClientResult("alice")), results);
        verify(users).findTop10ByRoleInAndUsernameStartingWithIgnoreCaseOrderByUsernameAsc(allowedRoles, "ali");
    }

    @Test
    void orderHistoryLookupRejectsNonClients() {
        when(users.findByUsernameAndRoleIn("admin", List.of(Role.CLIENT, Role.TRADING_OPS)))
                .thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.getClientOrders("admin", 0));
        verify(orders, never()).getOrderHistory("admin", null, null, null, null, null, null, 0, 100);
    }

    @Test
    void orderHistoryLookupAllowsTheTradingOperationsDemoAccount() {
        User bob = mock(User.class);
        when(bob.getUsername()).thenReturn("bob");
        when(users.findByUsernameAndRoleIn("bob", List.of(Role.CLIENT, Role.TRADING_OPS)))
                .thenReturn(Optional.of(bob));

        service.getClientOrders("bob", 0);

        verify(orders).getOrderHistory("bob", null, null, null, null, null, null, 0, 100);
    }

    @Test
    void orderLookupReturnsClientAndOrderDetails() {
        OrderHistory order = mock(OrderHistory.class);
        when(order.getId()).thenReturn(12L);
        when(order.getUserId()).thenReturn(42L);
        when(order.getSide()).thenReturn("BUY");
        when(order.getStatus()).thenReturn("EXECUTED");
        when(order.getSymbol()).thenReturn("AAPL");
        when(orderHistory.findById(12L)).thenReturn(Optional.of(order));
        when(users.findById(42L)).thenReturn(Optional.of(
                new User("alice", "alice@example.com", "hash")));

        AdminService.OrderLookupResult result = service.findClientOrder(12L);

        assertEquals("alice", result.username());
        assertEquals(12L, result.orderId());
        assertEquals("BUY", result.side());
        assertEquals("EXECUTED", result.status());
        assertEquals("AAPL", result.symbol());
    }

    @Test
    void orderLookupDoesNotExposeNonClientOrders() {
        OrderHistory order = mock(OrderHistory.class);
        User admin = mock(User.class);
        when(order.getUserId()).thenReturn(42L);
        when(orderHistory.findById(12L)).thenReturn(Optional.of(order));
        when(admin.getRole()).thenReturn(Role.ADMIN);
        when(users.findById(42L)).thenReturn(Optional.of(admin));

        assertThrows(ResponseStatusException.class, () -> service.findClientOrder(12L));
    }
}
