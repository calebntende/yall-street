package com.neueda.leap.service;

import com.neueda.leap.kafka.OrderEvent;
import com.neueda.leap.kafka.OrderEventRecorder;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.TradeHistory;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.model.Company;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.ArrayList;
import org.springframework.data.jpa.domain.Specification;
import jakarta.persistence.criteria.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.scheduling.annotation.Scheduled;

@Service
public class OrderService {

    private final UserRepository userRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final PortfolioPositionRepository positionRepository;
    private final MarketQuoteRepository marketQuoteRepository;
    private final TradeHistoryRepository tradeHistoryRepository;
    private final OrderHistoryRepository orderHistoryRepository;
    private final ApplicationEventPublisher events;
    private final MarketHoursService marketHoursService;
    private final OrderEventRecorder recorder;
    private final PortfolioSnapshotService portfolioSnapshots;
    private final CompanyRepository companyRepository;

    public OrderService(
            UserRepository userRepository,
            AccountBalanceRepository accountBalanceRepository,
            PortfolioPositionRepository positionRepository,
            MarketQuoteRepository marketQuoteRepository,
            TradeHistoryRepository tradeHistoryRepository,
            OrderHistoryRepository orderHistoryRepository,
            ApplicationEventPublisher events,
            MarketHoursService marketHoursService,
            OrderEventRecorder recorder,
            PortfolioSnapshotService portfolioSnapshots,
            CompanyRepository companyRepository) {
        this.userRepository = userRepository;
        this.accountBalanceRepository = accountBalanceRepository;
        this.positionRepository = positionRepository;
        this.marketQuoteRepository = marketQuoteRepository;
        this.tradeHistoryRepository = tradeHistoryRepository;
        this.orderHistoryRepository = orderHistoryRepository;
        this.events = events;
        this.marketHoursService = marketHoursService;
        this.recorder = recorder;
        this.portfolioSnapshots = portfolioSnapshots;
        this.companyRepository = companyRepository;
    }

    /** Crypto settles when it executes; everything else at market open on the next trading day. */
    private LocalDateTime settledAtFor(String symbol, LocalDateTime executedAt) {
        boolean crypto = companyRepository.findById(symbol)
                .map(company -> "crypto".equalsIgnoreCase(company.getType())).orElse(false);
        if (crypto) return executedAt;
        LocalDate settlementDay = marketHoursService.nextTradingDay(executedAt.toLocalDate());
        return marketHoursService.sessionFor(settlementDay).open().toLocalDateTime();
    }

    /** Raised inside the order transaction; listeners should act after commit. */
    public record OrderExecutedEvent(String username, String clientOrderId, OrderResult result) {}

    // Transactional here too: the call below is a self-invocation, so the proxy would not start one for it.
    @Transactional
    public OrderResult placeOrder(String side, String username, String requestedSymbol, int requestedQuantity) {
        return placeOrder(side, username, requestedSymbol, requestedQuantity, null);
    }

    @Transactional
    public OrderResult placeOrder(String side, String username, String requestedSymbol, int requestedQuantity, String clientOrderId) {
        return placeOrder(side, username, requestedSymbol, requestedQuantity, "MARKET", null, clientOrderId);
    }

    @Transactional
    public OrderResult placeOrder(String side, String username, String requestedSymbol, int requestedQuantity,
            String requestedOrderType, BigDecimal requestedLimitPrice, String clientOrderId) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
        String symbol = requestedSymbol.trim().toUpperCase(Locale.ROOT);
        String orderType = requestedOrderType == null ? "MARKET" : requestedOrderType.trim().toUpperCase(Locale.ROOT);
        if (!"MARKET".equals(orderType) && !"LIMIT".equals(orderType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Order type must be MARKET or LIMIT.");
        }
        if ("LIMIT".equals(orderType) && (requestedLimitPrice == null || requestedLimitPrice.signum() <= 0
                || requestedLimitPrice.scale() > 4)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Limit orders require a positive limit price with up to four decimal places.");
        }
        if ("MARKET".equals(orderType) && requestedLimitPrice != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Market orders cannot include a limit price.");
        }
        BigDecimal limitPrice = requestedLimitPrice;
        BigDecimal quantity = BigDecimal.valueOf(requestedQuantity);
        LocalDateTime submittedAt = LocalDateTime.now(MarketHoursService.MARKET_ZONE);

        // Lock the account first to serialize all trades for this user, then lock the position if needed.
        AccountBalance account = accountBalanceRepository.findByUserIdForUpdate(user.getId()).orElse(null);

        // Checked after the account lock, so a concurrent duplicate waits here and then sees the committed order.
        if (clientOrderId != null) {
            Optional<OrderHistory> prior = orderHistoryRepository.findByUserIdAndClientOrderId(user.getId(), clientOrderId);
            if (prior.isPresent()) return replay(prior.get(), side, symbol, quantity, orderType, limitPrice);
        }

        MarketQuote quote = marketQuoteRepository.findById(symbol).orElse(null);
        if (account == null) {
            return reject(user, clientOrderId, side, symbol, quantity, null, null, submittedAt,
                    orderType, limitPrice,
                    HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Trading account was not found.");
        }
        if (account.isDisabled()) {
            return reject(user, clientOrderId, side, symbol, quantity, null, null, submittedAt,
                    orderType, limitPrice,
                    HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED",
                    "This account is disabled. Contact support to resume trading.");
        }
        if (quote == null) {
            return reject(user, clientOrderId, side, symbol, quantity, null, null, submittedAt,
                    orderType, limitPrice,
                    HttpStatus.NOT_FOUND, "SYMBOL_NOT_FOUND", "No market quote is available for " + symbol + ".");
        }

        BigDecimal marketPrice = quote.getTradablePrice();
        BigDecimal reservePrice = "LIMIT".equals(orderType) ? limitPrice : marketPrice;
        BigDecimal reserveTotal = reservePrice.multiply(quantity).setScale(4, RoundingMode.HALF_UP);
        List<OrderHistory> openOrders = orderHistoryRepository.findByUserIdAndStatus(user.getId(), "PENDING");
        BigDecimal heldCash = heldCash(openOrders, null);
        PortfolioPosition position = positionRepository
                .findByUserIdAndSymbolForUpdate(user.getId(), symbol).orElse(null);
        BigDecimal heldShares = heldShares(openOrders, symbol, null);
        BigDecimal availableShares = (position == null ? BigDecimal.ZERO : position.getQuantity()).subtract(heldShares);

        if ("BUY".equals(side) && account.getCashBalance().subtract(heldCash).compareTo(reserveTotal) < 0) {
            return reject(user, clientOrderId, side, symbol, quantity, marketPrice, reserveTotal, submittedAt,
                    orderType, limitPrice, HttpStatus.CONFLICT, "INSUFFICIENT_FUNDS",
                    "There is not enough available cash for this order.");
        }
        if ("SELL".equals(side) && availableShares.compareTo(quantity) < 0) {
            return reject(user, clientOrderId, side, symbol, quantity, marketPrice, reserveTotal, submittedAt,
                    orderType, limitPrice, HttpStatus.CONFLICT, "INSUFFICIENT_SHARES",
                    "There are not enough available shares in the portfolio to complete this order.");
        }

        boolean marketOpen = marketHoursService.isMarketOpenNow();
        boolean limitTriggered = !"LIMIT".equals(orderType) || limitTriggered(side, marketPrice, limitPrice);
        if (!marketOpen || !limitTriggered) {
            BigDecimal heldPrice = "LIMIT".equals(orderType) ? limitPrice : marketPrice;
            OrderHistory queued = OrderHistory.pending(user.getId(), side, symbol, quantity, submittedAt,
                    heldPrice, orderType, limitPrice);
            queued.assignClientOrderId(clientOrderId);
            OrderHistory pending = orderHistoryRepository.save(queued);
            recorder.placed(username, clientOrderId, pending, OrderEvent.ORIGIN_PLACEMENT);
            OrderResult pendingResult = new OrderResult(HttpStatus.ACCEPTED, pending.getId(), side, "PENDING", symbol,
                    quantity, null, null, submittedAt, null, null,
                    !marketOpen
                            ? "The market is closed. Your order is scheduled to execute when the market reopens."
                            : "Your limit order is pending until the market reaches your limit price.",
                    false, orderType, limitPrice);
            events.publishEvent(new OrderExecutedEvent(username, clientOrderId, pendingResult));
            return pendingResult;
        }

        BigDecimal unitPrice = marketPrice;
        BigDecimal totalAmount = unitPrice.multiply(quantity).setScale(4, RoundingMode.HALF_UP);
        if ("BUY".equals(side) && account.getCashBalance().subtract(heldCash).compareTo(totalAmount) < 0) {
            return reject(user, clientOrderId, side, symbol, quantity, unitPrice, totalAmount, submittedAt,
                    orderType, limitPrice,
                    HttpStatus.CONFLICT, "INSUFFICIENT_FUNDS", "There is not enough cash for this order.");
        }

        if ("SELL".equals(side) && availableShares.compareTo(quantity) < 0) {
            return reject(user, clientOrderId, side, symbol, quantity, unitPrice, totalAmount, submittedAt,
                    orderType, limitPrice,
                    HttpStatus.CONFLICT, "INSUFFICIENT_SHARES",
                    "There are not enough shares in the portfolio to complete this order.");
        }

        if ("BUY".equals(side)) {
            account.debit(totalAmount);
            if (position == null) {
                position = new PortfolioPosition(user.getId(), symbol, quantity, unitPrice);
            } else {
                position.addShares(quantity, unitPrice);
            }
            positionRepository.save(position);
        } else {
            position.removeShares(quantity);
            if (position.getQuantity().signum() == 0) {
                positionRepository.delete(position);
            } else {
                positionRepository.save(position);
            }
            account.credit(totalAmount);
        }

        LocalDateTime executedAt = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
        OrderHistory filled = OrderHistory.executed(
                user.getId(), side, symbol, quantity, unitPrice, totalAmount, submittedAt, executedAt,
                orderType, limitPrice);
        filled.assignClientOrderId(clientOrderId);
        filled.assignSettledAt(settledAtFor(symbol, executedAt));
        OrderHistory order = orderHistoryRepository.save(filled);
        portfolioSnapshots.record(user.getId(), order.getId(), executedAt);
        TradeHistory trade = tradeHistoryRepository.save(new TradeHistory(
                user.getId(), side, symbol, quantity, unitPrice, totalAmount, executedAt));
        recorder.placed(username, clientOrderId, order, OrderEvent.ORIGIN_PLACEMENT);
        recorder.executed(order, clientOrderId, trade == null ? null : trade.getId());

        OrderResult executedResult = new OrderResult(HttpStatus.CREATED, order.getId(), side, "EXECUTED", symbol,
                quantity, unitPrice, totalAmount, submittedAt, executedAt, null, null,
                false, orderType, limitPrice);
        events.publishEvent(new OrderExecutedEvent(username, clientOrderId, executedResult));
        return executedResult;
    }

    @Scheduled(fixedDelayString = "${app.orders.pending-poll-ms:5000}")
    @Transactional
    public void executePendingOrdersWhenMarketOpens() {
        if (!marketHoursService.isMarketOpenNow()) return;

        List<OrderHistory> pendingOrders = orderHistoryRepository.findByStatusForUpdate(
                "PENDING", PageRequest.of(0, 100));
        for (OrderHistory order : pendingOrders) {
            executePendingOrder(order);
        }
    }

    private void executePendingOrder(OrderHistory order) {
        AccountBalance account = accountBalanceRepository.findByUserIdForUpdate(order.getUserId()).orElse(null);
        MarketQuote quote = marketQuoteRepository.findById(order.getSymbol()).orElse(null);
        if (account == null) {
            rejectPending(order, "ACCOUNT_NOT_FOUND", "Trading account was not found when the market reopened.");
            return;
        }
        if (account.isDisabled()) {
            rejectPending(order, "ACCOUNT_DISABLED", "The account was disabled when the market reopened.");
            return;
        }
        if (quote == null) {
            rejectPending(order, "SYMBOL_NOT_FOUND", "No market quote was available when the market reopened.");
            return;
        }

        BigDecimal unitPrice = quote.getTradablePrice();
        if ("LIMIT".equals(order.getOrderType()) && !limitTriggered(order.getSide(), unitPrice, order.getLimitPrice())) {
            return;
        }

        BigDecimal totalAmount = unitPrice.multiply(order.getQuantity()).setScale(4, RoundingMode.HALF_UP);
        List<OrderHistory> openOrders = orderHistoryRepository.findByUserIdAndStatus(order.getUserId(), "PENDING");
        BigDecimal otherHeldCash = heldCash(openOrders, order.getId());
        if ("BUY".equals(order.getSide())) {
            if (account.getCashBalance().subtract(otherHeldCash).compareTo(totalAmount) < 0) {
                rejectPending(order, "INSUFFICIENT_FUNDS", "There was not enough cash when the market reopened.");
                return;
            }
            account.debit(totalAmount);
            PortfolioPosition position = positionRepository
                    .findByUserIdAndSymbolForUpdate(order.getUserId(), order.getSymbol()).orElse(null);
            if (position == null) {
                position = new PortfolioPosition(order.getUserId(), order.getSymbol(), order.getQuantity(), unitPrice);
            } else {
                position.addShares(order.getQuantity(), unitPrice);
            }
            positionRepository.save(position);
        } else {
            PortfolioPosition position = positionRepository
                    .findByUserIdAndSymbolForUpdate(order.getUserId(), order.getSymbol()).orElse(null);
            BigDecimal otherHeldShares = heldShares(openOrders, order.getSymbol(), order.getId());
            BigDecimal available = (position == null ? BigDecimal.ZERO : position.getQuantity()).subtract(otherHeldShares);
            if (available.compareTo(order.getQuantity()) < 0) {
                rejectPending(order, "INSUFFICIENT_SHARES", "There were not enough shares when the market reopened.");
                return;
            }
            position.removeShares(order.getQuantity());
            if (position.getQuantity().signum() == 0) {
                positionRepository.delete(position);
            } else {
                positionRepository.save(position);
            }
            account.credit(totalAmount);
        }

        LocalDateTime executedAt = LocalDateTime.now(MarketHoursService.MARKET_ZONE);
        order.markExecuted(unitPrice, totalAmount, executedAt);
        order.assignSettledAt(settledAtFor(order.getSymbol(), executedAt));
        portfolioSnapshots.record(order.getUserId(), order.getId(), executedAt);
        TradeHistory trade = tradeHistoryRepository.save(new TradeHistory(order.getUserId(), order.getSide(),
                order.getSymbol(), order.getQuantity(), unitPrice, totalAmount, executedAt));
        recorder.executed(order, order.getClientOrderId(), trade == null ? null : trade.getId());
    }

    private void rejectPending(OrderHistory order, String code, String reason) {
        order.markRejected(code, reason);
        recorder.rejected(usernameOf(order.getUserId()), order.getClientOrderId(), order, OrderEvent.ORIGIN_SCHEDULED);
    }

    private String usernameOf(Long userId) {
        return userRepository.findById(userId).map(User::getUsername).orElse(null);
    }

    /** Returns the stored outcome of an earlier request with the same client order id; nothing is traded again. */
    private OrderResult replay(OrderHistory prior, String side, String symbol, BigDecimal quantity,
            String orderType, BigDecimal limitPrice) {
        if (!prior.getSide().equals(side) || !prior.getSymbol().equals(symbol)
                || prior.getQuantity().compareTo(quantity) != 0
                || !prior.getOrderType().equals(orderType)
                || !samePrice(prior.getLimitPrice(), limitPrice)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This client order id was already used for a different order.");
        }
        return storedResult(prior);
    }

    /** Authoritative stored outcome for a client order id, used by clients to reconcile an uncertain response. */
    @Transactional(readOnly = true)
    public Optional<OrderResult> findByClientOrderId(String username, String clientOrderId) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
        return orderHistoryRepository.findByUserIdAndClientOrderId(user.getId(), clientOrderId)
                .map(this::storedResult);
    }

    private OrderResult storedResult(OrderHistory prior) {
        String status = prior.getStatus();
        HttpStatus http = switch (status) {
            case "EXECUTED" -> HttpStatus.CREATED;
            case "PENDING" -> HttpStatus.ACCEPTED;
            default -> HttpStatus.CONFLICT;
        };
        String message = "PENDING".equals(status)
                ? "The market is closed. Your order is scheduled to execute when the market reopens."
                : prior.getRejectionReason();
        return new OrderResult(http, prior.getId(), prior.getSide(), status, prior.getSymbol(), prior.getQuantity(),
                prior.getUnitPrice(), prior.getTotalValue(), prior.getSubmittedAt(), prior.getExecutedAt(),
                prior.getRejectionCode(), message, true, prior.getOrderType(), prior.getLimitPrice());
    }

    @Transactional(readOnly = true)
    public List<OrderRecord> getOrderHistory(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
        return orderHistoryRepository.findTop100ByUserIdOrderBySubmittedAtDesc(user.getId()).stream()
                .map(OrderService::toRecord)
                .toList();
    }

    /** Cancels a scheduled order; its cash or share hold is released because holds come from PENDING rows. */
    @Transactional
    public OrderRecord cancelOrder(String username, Long orderId) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
        OrderHistory order = orderHistoryRepository.findByIdAndUserIdForUpdate(orderId, user.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        if (!"PENDING".equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only scheduled orders can be cancelled.");
        }
        order.markCancelled();
        recorder.cancelled(username, order.getClientOrderId(), order);
        return toRecord(order);
    }

    @Transactional(readOnly = true)
    public OrderPage getOrderHistory(String username, String status, LocalDateTime fromDate,
            LocalDateTime untilDate, int page, int pageSize) {
        return getOrderHistory(username, status, fromDate, untilDate, null, null, null, page, pageSize);
    }

    /** Order history with optional filters: symbol (contains), side (BUY/SELL) and instrument type (e.g. ETF). */
    @Transactional(readOnly = true)
    public OrderPage getOrderHistory(String username, String status, LocalDateTime fromDate,
            LocalDateTime untilDate, String symbol, String side, String instrumentType, int page, int pageSize) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
        if (fromDate != null && untilDate != null && fromDate.isAfter(untilDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Start date must not be after end date.");
        }
        List<String> typeSymbols = instrumentType == null || instrumentType.isBlank() ? null
                : companyRepository.findByTypeIgnoreCase(instrumentType.trim()).stream().map(Company::getSymbol).toList();
        Specification<OrderHistory> filters = (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(criteriaBuilder.equal(root.get("userId"), user.getId()));
            if (status != null) predicates.add(criteriaBuilder.equal(root.get("status"), status));
            if (fromDate != null) predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("submittedAt"), fromDate));
            if (untilDate != null) predicates.add(criteriaBuilder.lessThan(root.get("submittedAt"), untilDate));
            if (symbol != null && !symbol.isBlank()) {
                predicates.add(criteriaBuilder.like(criteriaBuilder.upper(root.get("symbol")),
                        "%" + symbol.trim().toUpperCase(Locale.ROOT) + "%"));
            }
            if (side != null && !side.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("side"), side.toUpperCase(Locale.ROOT)));
            }
            if (typeSymbols != null) {
                predicates.add(typeSymbols.isEmpty()
                        ? criteriaBuilder.disjunction()
                        : root.get("symbol").in(typeSymbols));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
        Page<OrderHistory> results = orderHistoryRepository.findAll(filters,
                PageRequest.of(page, pageSize, Sort.by(Sort.Order.desc("submittedAt"), Sort.Order.desc("id"))));
        return new OrderPage(results.getContent().stream().map(OrderService::toRecord).toList(),
                results.getNumber(), results.getSize(), results.getTotalPages(), results.getTotalElements());
    }

    @Transactional
        public Optional<OrderRecord> updateOrderNotes(String username, Long orderId, String notes) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Authenticated user not found"));
                Optional<OrderHistory> matchingOrder = orderHistoryRepository.findByIdAndUserId(orderId, user.getId());
                if (matchingOrder.isEmpty()) return Optional.empty();
                OrderHistory order = matchingOrder.get();
        order.updateNotes(notes == null || notes.isBlank() ? null : notes.trim());
                return Optional.of(toRecord(order));
    }

    private static OrderRecord toRecord(OrderHistory order) {
        return new OrderRecord(order.getId(), order.getSide(), order.getStatus(), order.getSymbol(),
                order.getQuantity(), order.getUnitPrice(), order.getTotalValue(), order.getSubmittedAt(),
                order.getExecutedAt(), order.getRejectionCode(), order.getRejectionReason(), order.getNotes(),
                order.getStatusChangedAt(), order.getSettledAt(),
                order.isSettled(LocalDateTime.now(MarketHoursService.MARKET_ZONE)),
                order.getOrderType(), order.getLimitPrice());
    }

    private OrderResult reject(User user, String clientOrderId, String side, String symbol, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime submittedAt,
            String orderType, BigDecimal limitPrice,
            HttpStatus status, String code, String reason) {
        OrderHistory order = orderHistoryRepository.save(OrderHistory.rejected(user.getId(), side, symbol, quantity,
                unitPrice, totalAmount, submittedAt, code, reason, orderType, limitPrice));
        recorder.placed(user.getUsername(), clientOrderId, order, OrderEvent.ORIGIN_PLACEMENT);
        recorder.rejected(user.getUsername(), clientOrderId, order, OrderEvent.ORIGIN_PLACEMENT);
        events.publishEvent(new AdminMetricsPublisher.MetricsChanged());
        return new OrderResult(status, order.getId(), side, "REJECTED", symbol, quantity,
                unitPrice, totalAmount, submittedAt, null, code, reason, false, orderType, limitPrice);
    }

    private static BigDecimal heldCash(List<OrderHistory> openOrders, Long exceptOrderId) {
        return openOrders.stream()
                .filter(order -> "BUY".equals(order.getSide()) && order.getQuotedPrice() != null
                        && (exceptOrderId == null || !exceptOrderId.equals(order.getId())))
                .map(order -> order.getQuotedPrice().multiply(order.getQuantity()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal heldShares(List<OrderHistory> openOrders, String symbol, Long exceptOrderId) {
        return openOrders.stream()
                .filter(order -> "SELL".equals(order.getSide()) && symbol.equals(order.getSymbol())
                        && (exceptOrderId == null || !exceptOrderId.equals(order.getId())))
                .map(OrderHistory::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static boolean limitTriggered(String side, BigDecimal marketPrice, BigDecimal limitPrice) {
        return "BUY".equals(side)
                ? marketPrice.compareTo(limitPrice) <= 0
                : marketPrice.compareTo(limitPrice) >= 0;
    }

    private static boolean samePrice(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    public record OrderResult(
            HttpStatus httpStatus,
            Long orderId,
            String side,
            String status,
            String symbol,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal totalAmount,
            LocalDateTime submittedAt,
            LocalDateTime executedAt,
            String code,
            String message,
            boolean replayed,
            String orderType,
            BigDecimal limitPrice) {

        public OrderResult(HttpStatus httpStatus, Long orderId, String side, String status, String symbol,
                BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime submittedAt,
                LocalDateTime executedAt, String code, String message) {
            this(httpStatus, orderId, side, status, symbol, quantity, unitPrice, totalAmount, submittedAt,
                    executedAt, code, message, false, "MARKET", null);
        }

        public OrderResult(HttpStatus httpStatus, Long orderId, String side, String status, String symbol,
                BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalAmount, LocalDateTime submittedAt,
                LocalDateTime executedAt, String code, String message, boolean replayed) {
            this(httpStatus, orderId, side, status, symbol, quantity, unitPrice, totalAmount, submittedAt,
                    executedAt, code, message, replayed, "MARKET", null);
        }
    }

    public record OrderRecord(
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
            String notes,
            LocalDateTime statusChangedAt,
            LocalDateTime settledAt,
            boolean settled,
            String orderType,
            BigDecimal limitPrice) {}

    public record OrderPage(List<OrderRecord> content, int page, int pageSize, int totalPages, long totalElements) {}
}
