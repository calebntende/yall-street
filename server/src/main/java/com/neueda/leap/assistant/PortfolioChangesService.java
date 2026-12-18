package com.neueda.leap.assistant;

import com.neueda.leap.assistant.FinancialData.Chart;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.OrderHistory;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.PortfolioSnapshot;
import com.neueda.leap.model.PortfolioSnapshotPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.OrderHistoryRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Compares the account with its snapshot at the most recent executed transaction. */
@Service
public class PortfolioChangesService {

    private final AccountBalanceRepository balances;
    private final PortfolioPositionRepository positions;
    private final MarketQuoteRepository quotes;
    private final OrderHistoryRepository orders;
    private final PortfolioSnapshotRepository snapshots;
    private final PortfolioSnapshotPositionRepository snapshotPositions;

    public PortfolioChangesService(AccountBalanceRepository balances, PortfolioPositionRepository positions,
            MarketQuoteRepository quotes, OrderHistoryRepository orders, PortfolioSnapshotRepository snapshots,
            PortfolioSnapshotPositionRepository snapshotPositions) {
        this.balances = balances;
        this.positions = positions;
        this.quotes = quotes;
        this.orders = orders;
        this.snapshots = snapshots;
        this.snapshotPositions = snapshotPositions;
    }

    public QueryHandler.Result changes(User user) {
        OrderHistory lastOrder = orders.findTopByUserIdAndStatusOrderByExecutedAtDescIdDesc(user.getId(), "EXECUTED")
                .orElse(null);
        if (lastOrder == null) {
            return QueryHandler.Result.fail(IntentClassifier.Intent.PORTFOLIO_CHANGES,
                    "I couldn't find a completed transaction to compare your portfolio with.");
        }

        PortfolioSnapshot snapshot = snapshots.findByUserIdAndOrderId(user.getId(), lastOrder.getId()).orElse(null);
        if (snapshot == null) {
            return QueryHandler.Result.fail(IntentClassifier.Intent.PORTFOLIO_CHANGES,
                    "I don't have a saved portfolio snapshot from your last transaction, so I can't make an accurate "
                            + "before-and-after comparison yet. New completed transactions will be tracked when all "
                            + "current holdings have prices available.");
        }

        List<PortfolioPosition> currentPositions = positions.findAllByUserId(user.getId());
        Map<String, MarketQuote> currentQuotes = currentPositions.isEmpty() ? Map.of()
                : quotes.findAllBySymbolIn(currentPositions.stream().map(PortfolioPosition::getSymbol).toList())
                        .stream().collect(Collectors.toMap(MarketQuote::getSymbol, Function.identity()));
        List<String> unpriced = currentPositions.stream()
                .map(PortfolioPosition::getSymbol)
                .filter(symbol -> !currentQuotes.containsKey(symbol))
                .toList();
        if (!unpriced.isEmpty()) {
            return QueryHandler.Result.fail(IntentClassifier.Intent.PORTFOLIO_CHANGES,
                    "I can't compare the whole portfolio because current prices are unavailable for "
                            + String.join(", ", unpriced) + ".");
        }

        Map<String, PortfolioSnapshotPosition> before = snapshotPositions.findAllBySnapshotId(snapshot.getId())
                .stream().collect(Collectors.toMap(PortfolioSnapshotPosition::getSymbol, Function.identity()));
        Map<String, PortfolioPosition> current = currentPositions.stream()
                .collect(Collectors.toMap(PortfolioPosition::getSymbol, Function.identity()));
        AccountBalance account = balances.findById(user.getId()).orElse(null);
        if (account == null) {
            return QueryHandler.Result.fail(IntentClassifier.Intent.PORTFOLIO_CHANGES,
                    "I couldn't load your account balance, so I can't compare the whole portfolio.");
        }
        BigDecimal currentCash = account.getCashBalance();
        BigDecimal currentEquity = currentPositions.stream()
                .map(position -> position.getQuantity().multiply(currentQuotes.get(position.getSymbol()).getCurrentPrice()))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(4, RoundingMode.HALF_UP);

        List<String> symbols = new ArrayList<>(before.keySet());
        current.keySet().stream().filter(symbol -> !before.containsKey(symbol)).forEach(symbols::add);
        List<Map<String, Object>> changes = new ArrayList<>();
        for (String symbol : symbols) {
            PortfolioSnapshotPosition old = before.get(symbol);
            PortfolioPosition now = current.get(symbol);
            BigDecimal oldQuantity = old == null ? BigDecimal.ZERO : old.getQuantity();
            BigDecimal newQuantity = now == null ? BigDecimal.ZERO : now.getQuantity();
            BigDecimal oldValue = old == null ? BigDecimal.ZERO : old.getMarketValue();
            BigDecimal newValue = now == null ? BigDecimal.ZERO
                    : now.getQuantity().multiply(currentQuotes.get(symbol).getCurrentPrice());
            BigDecimal quantityChange = newQuantity.subtract(oldQuantity);
            BigDecimal valueChange = newValue.subtract(oldValue).setScale(4, RoundingMode.HALF_UP);
            if (quantityChange.signum() != 0 || valueChange.signum() != 0) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("symbol", symbol);
                row.put("quantityChange", signedQuantity(quantityChange));
                row.put("valueChange", valueChange);
                changes.add(row);
            }
        }
        changes.sort(Comparator.comparingDouble(row -> -Math.abs(((BigDecimal) row.get("valueChange")).doubleValue())));

        BigDecimal cashChange = currentCash.subtract(snapshot.getCashBalance()).setScale(4, RoundingMode.HALF_UP);
        BigDecimal equityChange = currentEquity.subtract(snapshot.getEquityValue()).setScale(4, RoundingMode.HALF_UP);
        BigDecimal currentTotal = currentCash.add(currentEquity).setScale(4, RoundingMode.HALF_UP);
        BigDecimal totalChange = currentTotal.subtract(snapshot.getTotalAccountValue()).setScale(4, RoundingMode.HALF_UP);
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("lastTransaction", lastOrder.getSide() + " " + quantity(lastOrder.getQuantity()) + " "
                + lastOrder.getSymbol() + " at " + money(lastOrder.getUnitPrice()) + " on " + lastOrder.getExecutedAt());
        facts.put("currentTotal", currentTotal);
        facts.put("totalChange", totalChange);
        facts.put("cashChange", cashChange);
        facts.put("equityChange", equityChange);
        facts.put("positions", changes);

        Chart chart = changes.isEmpty() ? null : new Chart("bar", "Holding value change since last transaction", "USD",
                changes.stream().map(row -> (String) row.get("symbol")).toList(),
                List.of(new Chart.Line("Change in value",
                        changes.stream().map(row -> ((BigDecimal) row.get("valueChange")).doubleValue()).toList())));
        return new QueryHandler.Result(IntentClassifier.Intent.PORTFOLIO_CHANGES, facts,
                List.of(new QueryHandler.Source("Portfolio snapshot and current market data", snapshot.getRecordedAt().toString())),
                chart, null);
    }

    private static String quantity(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String signedQuantity(BigDecimal value) {
        return (value.signum() > 0 ? "+" : "") + quantity(value);
    }

    private static String money(BigDecimal value) {
        return String.format(java.util.Locale.US, "$%,.2f", value);
    }
}
