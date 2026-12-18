package com.neueda.leap.service;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.PortfolioSnapshot;
import com.neueda.leap.model.PortfolioSnapshotPosition;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Captures the whole account immediately after each executed order. */
@Service
public class PortfolioSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(PortfolioSnapshotService.class);

    private final AccountBalanceRepository balances;
    private final PortfolioPositionRepository positions;
    private final MarketQuoteRepository quotes;
    private final PortfolioSnapshotRepository snapshots;
    private final PortfolioSnapshotPositionRepository snapshotPositions;

    public PortfolioSnapshotService(AccountBalanceRepository balances, PortfolioPositionRepository positions,
            MarketQuoteRepository quotes, PortfolioSnapshotRepository snapshots,
            PortfolioSnapshotPositionRepository snapshotPositions) {
        this.balances = balances;
        this.positions = positions;
        this.quotes = quotes;
        this.snapshots = snapshots;
        this.snapshotPositions = snapshotPositions;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long userId, Long orderId, LocalDateTime recordedAt) {
        List<PortfolioPosition> held = positions.findAllByUserId(userId);
        Map<String, MarketQuote> quotesBySymbol = held.isEmpty() ? Map.of()
                : quotes.findAllBySymbolIn(held.stream().map(PortfolioPosition::getSymbol).toList())
                        .stream().collect(Collectors.toMap(MarketQuote::getSymbol, Function.identity()));
        if (held.stream().anyMatch(position -> !quotesBySymbol.containsKey(position.getSymbol()))) {
            log.warn("Skipping portfolio snapshot for user {} and order {} because a held position has no quote",
                    userId, orderId);
            return;
        }

        BigDecimal cash = balances.findById(userId)
                .orElseThrow(() -> new IllegalStateException("Account balance is missing for user " + userId))
                .getCashBalance();
        List<PositionValue> details = held.stream().map(position -> {
            BigDecimal value = position.getQuantity().multiply(quotesBySymbol.get(position.getSymbol()).getCurrentPrice())
                    .setScale(4, RoundingMode.HALF_UP);
            return new PositionValue(position.getSymbol(), position.getQuantity(), value);
        }).toList();
        BigDecimal equity = details.stream().map(PositionValue::marketValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(4, RoundingMode.HALF_UP);
        BigDecimal total = cash.add(equity).setScale(4, RoundingMode.HALF_UP);

        PortfolioSnapshot snapshot = snapshots.save(new PortfolioSnapshot(
                userId, orderId, cash, equity, total, recordedAt));
        snapshotPositions.saveAll(details.stream()
                .map(position -> new PortfolioSnapshotPosition(snapshot.getId(), position.symbol(),
                        position.quantity(), position.marketValue()))
                .toList());
    }

    private record PositionValue(String symbol, BigDecimal quantity, BigDecimal marketValue) {}
}
