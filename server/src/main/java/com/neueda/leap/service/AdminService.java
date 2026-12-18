package com.neueda.leap.service;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.Role;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.TradeHistory;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import java.time.Instant;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminService {

    private static final int ORDER_PAGE_SIZE = 100;
    private static final List<Role> ORDER_HISTORY_ROLES = List.of(Role.CLIENT, Role.TRADING_OPS);

    private final UserRepository userRepository;
    private final OrderHistoryRepository orderHistoryRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final TradeHistoryRepository tradeHistoryRepository;
    private final OrderService orderService;

    public AdminService(
            UserRepository userRepository,
            OrderHistoryRepository orderHistoryRepository,
            AccountBalanceRepository accountBalanceRepository,
            TradeHistoryRepository tradeHistoryRepository,
            OrderService orderService) {
        this.userRepository = userRepository;
        this.orderHistoryRepository = orderHistoryRepository;
        this.accountBalanceRepository = accountBalanceRepository;
        this.tradeHistoryRepository = tradeHistoryRepository;
        this.orderService = orderService;
    }

    @Transactional(readOnly = true)
    public List<AdminTrade> getRecentTrades() {
        List<TradeHistory> trades = tradeHistoryRepository.findTop50ByOrderByExecutedAtDesc();
        // Trades carry no order id, so match each one to its order by client, symbol, side and fill time.
        java.util.Map<String, OrderHistory> orders = new java.util.HashMap<>();
        if (!trades.isEmpty()) {
            LocalDateTime first = trades.stream().map(TradeHistory::getExecutedAt)
                    .min(java.util.Comparator.naturalOrder()).orElseThrow();
            LocalDateTime last = trades.stream().map(TradeHistory::getExecutedAt)
                    .max(java.util.Comparator.naturalOrder()).orElseThrow();
            orderHistoryRepository.findExecutedBetween(first, last.plusSeconds(1))
                    .forEach(order -> orders.put(tradeKey(order.getUserId(), order.getSymbol(),
                            order.getSide(), order.getExecutedAt()), order));
        }
        LocalDateTime now = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
        return trades.stream()
                .map(trade -> {
                    OrderHistory order = orders.get(tradeKey(trade.getUserId(), trade.getSymbol(),
                            trade.getSide(), trade.getExecutedAt()));
                    LocalDateTime settledAt = order == null ? null : order.getSettledAt();
                    boolean settled = order != null && order.isSettled(now);
                    return new AdminTrade(trade.getId(), order == null ? null : order.getId(),
                            trade.getUserId(), trade.getUserId(), trade.getSide(),
                            trade.getSymbol(), trade.getQuantity(), trade.getUnitPrice(), trade.getTotalValue(),
                            "USD", trade.getExecutedAt().atZone(MarketHoursService.MARKET_ZONE).toInstant(),
                            settled ? "SETTLED" : "EXECUTED",
                            settledAt == null ? null : settledAt.atZone(MarketHoursService.MARKET_ZONE).toInstant(),
                            order == null ? "MARKET" : order.getOrderType(),
                            order == null ? null : order.getLimitPrice());
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AdminLimitOrder> getOpenLimitOrders() {
        List<OrderHistory> orders = orderHistoryRepository
                .findTop50ByOrderTypeAndStatusOrderBySubmittedAtDescIdDesc("LIMIT", "PENDING");
        if (orders.isEmpty()) return List.of();

        Set<Long> userIds = new HashSet<>();
        orders.forEach(order -> userIds.add(order.getUserId()));
        Map<Long, String> usernames = new HashMap<>();
        userRepository.findAllById(userIds).stream()
                .filter(user -> ORDER_HISTORY_ROLES.contains(user.getRole()))
                .forEach(user -> usernames.put(user.getId(), user.getUsername()));

        return orders.stream()
                .filter(order -> usernames.containsKey(order.getUserId()))
                .map(order -> new AdminLimitOrder(usernames.get(order.getUserId()), order.getId(), order.getSide(),
                        order.getSymbol(), order.getQuantity(), order.getLimitPrice(), order.getStatus(),
                        order.getSubmittedAt()))
                .toList();
    }

    private static String tradeKey(Long userId, String symbol, String side, LocalDateTime executedAt) {
        return userId + "|" + symbol + "|" + side + "|" + executedAt;
    }

    private static final java.time.Duration STUCK_ORDER_AGE = java.time.Duration.ofMinutes(15);

    @Transactional(readOnly = true)
    public DashboardMetrics getDashboardMetrics() {
        LocalDateTime todayStart = LocalDate.now(MarketHoursService.MARKET_ZONE).atStartOfDay();
        LocalDateTime tomorrowStart = todayStart.plusDays(1);
        LocalDateTime yesterdayStart = todayStart.minusDays(1);

        return new DashboardMetrics(
                userRepository.countByRoleIn(ORDER_HISTORY_ROLES),
                userRepository.countByRoleInAndCreatedAtBefore(ORDER_HISTORY_ROLES, todayStart),
                orderHistoryRepository.countBySubmittedAtGreaterThanEqualAndSubmittedAtLessThan(
                        todayStart, tomorrowStart),
                orderHistoryRepository.countBySubmittedAtGreaterThanEqualAndSubmittedAtLessThan(
                        yesterdayStart, todayStart),
                orderHistoryRepository.sumExecutedTotalValueBetween(todayStart, tomorrowStart),
                orderHistoryRepository.sumExecutedTotalValueBetween(yesterdayStart, todayStart));
    }

    @Transactional(readOnly = true)
    public List<AdminAlert> getAlerts() {
        LocalDateTime now = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
        LocalDateTime todayStart = LocalDate.now(MarketHoursService.MARKET_ZONE).atStartOfDay();
        List<OrderHistory> rejected = orderHistoryRepository
                .findTop20ByStatusAndSubmittedAtGreaterThanEqualOrderBySubmittedAtDesc("REJECTED", todayStart);
        List<OrderHistory> stuck = orderHistoryRepository
                .findTop20ByStatusAndSubmittedAtBetweenOrderBySubmittedAtDesc(
                        "PENDING", todayStart.minusDays(1), now.minus(STUCK_ORDER_AGE));

        java.util.Set<Long> userIds = new java.util.HashSet<>();
        rejected.forEach(order -> userIds.add(order.getUserId()));
        stuck.forEach(order -> userIds.add(order.getUserId()));
        java.util.Map<Long, String> usernames = new java.util.HashMap<>();
        userRepository.findAllById(userIds).forEach(user -> usernames.put(user.getId(), user.getUsername()));

        List<AdminAlert> alerts = new java.util.ArrayList<>();
        for (OrderHistory order : rejected) {
            String reason = order.getRejectionReason() == null ? "No reason recorded" : order.getRejectionReason();
            alerts.add(new AdminAlert("WARNING", "Order rejected",
                    describe(order, usernames) + " · " + reason, order.getSubmittedAt()));
        }
        for (OrderHistory order : stuck) {
            alerts.add(new AdminAlert("CRITICAL", "Order pending too long",
                    describe(order, usernames) + " · still pending after "
                            + STUCK_ORDER_AGE.toMinutes() + " minutes", order.getSubmittedAt()));
        }
        return alerts.stream()
                .sorted(java.util.Comparator.comparing(AdminAlert::occurredAt).reversed())
                .limit(20)
                .toList();
    }

    private static String describe(OrderHistory order, java.util.Map<Long, String> usernames) {
        return usernames.getOrDefault(order.getUserId(), "Unknown client") + " · "
                + order.getSide() + " " + order.getSymbol();
    }

    @Transactional(readOnly = true)
    public List<VolumePoint> getVolumeHistory(String range) {
        String normalized = range.toUpperCase(Locale.ROOT);
        LocalDateTime todayStart = LocalDate.now(MarketHoursService.MARKET_ZONE).atStartOfDay();
        ChronoUnit unit;
        LocalDateTime first;
        int buckets;
        switch (normalized) {
            case "1D" -> { unit = ChronoUnit.HOURS; first = todayStart; buckets = 24; }
            case "7D" -> { unit = ChronoUnit.DAYS; first = todayStart.minusDays(6); buckets = 7; }
            case "1M" -> { unit = ChronoUnit.DAYS; first = todayStart.minusDays(29); buckets = 30; }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported range");
        }
        LocalDateTime end = first.plus(buckets, unit);
        BigDecimal[] totals = new BigDecimal[buckets];
        java.util.Arrays.fill(totals, BigDecimal.ZERO);
        for (OrderHistory order : orderHistoryRepository.findExecutedBetween(first, end)) {
            if (order.getExecutedAt() == null || order.getTotalValue() == null) continue;
            int index = (int) unit.between(first, order.getExecutedAt());
            if (index >= 0 && index < buckets) totals[index] = totals[index].add(order.getTotalValue());
        }
        return java.util.stream.IntStream.range(0, buckets)
                .mapToObj(i -> new VolumePoint(first.plus(i, unit), totals[i]))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ClientResult> searchClients(String query) {
        String prefix = query.trim();
        if (prefix.isEmpty()) {
            return userRepository.findByRoleInOrderByUsernameAsc(ORDER_HISTORY_ROLES).stream()
                    .map(user -> new ClientResult(user.getUsername()))
                    .toList();
        }
        return userRepository
                .findTop10ByRoleInAndUsernameStartingWithIgnoreCaseOrderByUsernameAsc(ORDER_HISTORY_ROLES, prefix)
                .stream()
                .map(user -> new ClientResult(user.getUsername()))
                .toList();
    }

    @Transactional(readOnly = true)
    public User requireClient(String username) {
        return userRepository.findByUsernameAndRoleIn(username, ORDER_HISTORY_ROLES)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found"));
    }

    @Transactional(readOnly = true)
    public ClientAccount getClientAccount(String username) {
        User client = requireClient(username);
        return toClientAccount(client, accountBalanceRepository.findById(client.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found")));
    }

    @Transactional
    public ClientAccount setClientAccountDisabled(String username, boolean disabled) {
        User client = requireClient(username);
        AccountBalance account = accountBalanceRepository.findByUserIdForUpdate(client.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        account.setDisabled(disabled);
        return toClientAccount(client, accountBalanceRepository.save(account));
    }

    @Transactional(readOnly = true)
    public ClientProfile getClientProfile(String username) {
        User client = requireClient(username);
        return new ClientProfile(client.getUsername(), client.getEmail(), client.getDateOfBirth(),
                client.getCitizenshipStatus(), client.getStreetAddress(), client.getCity(),
                client.getState(), client.getZipCode());
    }

    private static ClientAccount toClientAccount(User client, AccountBalance account) {
        return new ClientAccount(client.getUsername(), account.getAccountNumber(), account.getStatus());
    }

    @Transactional(readOnly = true)
    public OrderService.OrderPage getClientOrders(String username, int page) {
        return getClientOrders(username, page, null, null, null);
    }

    @Transactional(readOnly = true)
    public OrderService.OrderPage getClientOrders(String username, int page, String symbol, String side,
            String instrumentType) {
        User client = requireClient(username);
        return orderService.getOrderHistory(client.getUsername(), null, null, null, symbol, side, instrumentType,
                page, ORDER_PAGE_SIZE);
    }

    @Transactional(readOnly = true)
    public OrderLookupResult findClientOrder(Long orderId) {
        OrderHistory order = orderHistoryRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        User client = userRepository.findById(order.getUserId())
                .filter(user -> ORDER_HISTORY_ROLES.contains(user.getRole()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        return new OrderLookupResult(
                client.getUsername(),
                order.getId(),
                order.getSide(),
                order.getStatus(),
                order.getSymbol(),
                order.getQuantity(),
                order.getUnitPrice(),
                order.getTotalValue(),
                order.getSubmittedAt(),
                order.getExecutedAt(),
                order.getRejectionCode(),
                order.getRejectionReason(),
                order.getStatusChangedAt(),
                order.getSettledAt(),
                order.isSettled(LocalDateTime.now(MarketHoursService.MARKET_ZONE)),
                order.getOrderType(),
                order.getLimitPrice());
    }

    public record ClientResult(String username) {}

    public record ClientAccount(String username, String accountNumber, String status) {}

    public record ClientProfile(
            String username,
            String email,
            java.time.LocalDate dateOfBirth,
            String citizenshipStatus,
            String streetAddress,
            String city,
            String state,
            String zipCode) {}

    public record AdminAlert(String severity, String title, String detail, LocalDateTime occurredAt) {}

    public record AdminTrade(
            Long tradeId,
            Long orderId,
            Long accountId,
            Long userId,
            String tradeType,
            String stockSymbol,
            BigDecimal quantity,
            BigDecimal executionPrice,
            BigDecimal totalAmount,
            String currency,
            Instant executionTimestamp,
            String status,
            Instant settledAt,
            String orderType,
            BigDecimal limitPrice) {}

    public record AdminLimitOrder(
            String username,
            Long orderId,
            String side,
            String symbol,
            BigDecimal quantity,
            BigDecimal limitPrice,
            String status,
            LocalDateTime submittedAt) {}

    public record VolumePoint(LocalDateTime start, BigDecimal volume) {}

    public record DashboardMetrics(
            long activeUsers,
            long activeUsersYesterday,
            long ordersToday,
            long ordersYesterday,
            BigDecimal tradingVolumeToday,
            BigDecimal tradingVolumeYesterday) {}

    public record OrderLookupResult(
            String username,
            Long orderId,
            String side,
            String status,
            String symbol,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal totalAmount,
            LocalDateTime submittedAt,
            LocalDateTime executedAt,
            String rejectionCode,
            String rejectionReason,
            LocalDateTime statusChangedAt,
            LocalDateTime settledAt,
            boolean settled,
            String orderType,
            BigDecimal limitPrice) {}
}
