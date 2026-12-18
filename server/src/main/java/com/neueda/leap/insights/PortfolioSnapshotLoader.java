package com.neueda.leap.insights;

import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import com.neueda.leap.insights.PortfolioSnapshot.Series;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.AccountValueHistory;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.AccountValueHistoryRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.service.MarketDataProvider;
import com.neueda.leap.service.MarketDataProvider.Point;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Reads the user's holdings, cash, prices, history and trading activity into a {@link PortfolioSnapshot}. */
@Component
public class PortfolioSnapshotLoader {

    private static final Logger log = LoggerFactory.getLogger(PortfolioSnapshotLoader.class);

    private final PortfolioPositionRepository positions;
    private final AccountBalanceRepository accounts;
    private final MarketQuoteRepository quotes;
    private final AccountValueHistoryRepository accountHistory;
    private final TradeHistoryRepository trades;
    private final MarketDataProvider market;
    private final SectorCatalog sectors;
    private final InsightProperties props;
    private final AnalyticsSnapshotStore store;

    public PortfolioSnapshotLoader(PortfolioPositionRepository positions, AccountBalanceRepository accounts,
            MarketQuoteRepository quotes, AccountValueHistoryRepository accountHistory, TradeHistoryRepository trades,
            MarketDataProvider market, SectorCatalog sectors, InsightProperties props, AnalyticsSnapshotStore store) {
        this.positions = positions;
        this.accounts = accounts;
        this.quotes = quotes;
        this.accountHistory = accountHistory;
        this.trades = trades;
        this.market = market;
        this.sectors = sectors;
        this.props = props;
        this.store = store;
    }

    public PortfolioSnapshot load(long userId) {
        Instant now = Instant.now();
        double cash = accounts.findById(userId).map(AccountBalance::getCashBalance).map(BigDecimal::doubleValue).orElse(0.0);
        List<PortfolioPosition> pos = positions.findAllByUserId(userId).stream()
                .filter(p -> p.getQuantity() != null && p.getQuantity().signum() > 0).toList();

        Set<String> symbols = new LinkedHashSet<>();
        pos.forEach(p -> symbols.add(p.getSymbol()));
        Map<String, MarketQuote> quoteBySymbol = new HashMap<>();
        Set<String> quoteSymbols = new LinkedHashSet<>(symbols);
        quoteSymbols.add(props.getBenchmarkSymbol());
        quotes.findAllBySymbolIn(quoteSymbols).forEach(q -> quoteBySymbol.put(q.getSymbol(), q));

        List<Holding> holdings = new ArrayList<>();
        for (PortfolioPosition p : pos) {
            MarketQuote q = quoteBySymbol.get(p.getSymbol());
            // Without a price the holding cannot be valued; fall back to cost rather than inventing a price.
            double price = q != null && q.getCurrentPrice() != null ? q.getCurrentPrice().doubleValue()
                    : p.getAveragePrice().doubleValue();
            Double daily = q != null && q.getDailyChangePercent() != null
                    ? q.getDailyChangePercent().doubleValue() / 100.0 : null;
            holdings.add(new Holding(p.getSymbol(), p.getQuantity().doubleValue(), p.getAveragePrice().doubleValue(),
                    price, daily, sectors.sectorOf(p.getSymbol())));
        }

        Map<String, Series> histories = new LinkedHashMap<>();
        Set<String> historySymbols = new LinkedHashSet<>(symbols);
        historySymbols.add(props.getBenchmarkSymbol());
        for (String s : historySymbols) history(s).ifPresent(series -> histories.put(s, series));

        LocalDateTime nowLocal = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        int recent = (int) trades.countExecutedBetween(userId, nowLocal.minusDays(30), nowLocal.plusMinutes(1));
        long earlier = trades.countExecutedBetween(userId, nowLocal.minusDays(120), nowLocal.minusDays(30));
        Double baseline = earlier > 0 ? earlier / 3.0 : null;

        Double previousHhi = store.find(userId).map(AnalyticsSnapshotStore.Stored::hhi).orElse(null);
        return new PortfolioSnapshot(now, cash, holdings, histories, props.getBenchmarkSymbol(),
                accountValues(userId), new double[0], recent, baseline, Map.of(), previousHhi);
    }

    /** Latest price for any symbol with a stored quote; empty when the symbol is unknown. */
    public Optional<Double> price(String symbol) {
        return quotes.findById(symbol).map(MarketQuote::getCurrentPrice).map(BigDecimal::doubleValue)
                .filter(p -> p > 0);
    }

    public Optional<Series> history(String symbol) {
        try {
            Optional<List<Point>> points = market.history(symbol, props.getHistoryRange());
            if (points.isEmpty() || points.get().isEmpty()) return Optional.empty();
            TreeMap<String, Double> byDate = new TreeMap<>();
            for (Point p : points.get()) {
                if (p.timestamp() == null || p.timestamp().length() < 10 || p.value() == null) continue;
                byDate.put(p.timestamp().substring(0, 10), p.value().doubleValue());
            }
            return byDate.isEmpty() ? Optional.empty() : Optional.of(toSeries(byDate));
        } catch (RuntimeException e) {
            log.warn("History unavailable for {}: {}", symbol, e.toString());
            return Optional.empty();
        }
    }

    private Series accountValues(long userId) {
        List<AccountValueHistory> rows = new ArrayList<>(accountHistory.findTop90ByUserIdOrderByRecordedAtDesc(userId));
        Collections.reverse(rows);
        TreeMap<String, Double> byDate = new TreeMap<>();
        for (AccountValueHistory h : rows) {
            byDate.put(h.getRecordedAt().toLocalDate().toString(), h.getTotalAccountValue().doubleValue());
        }
        return byDate.isEmpty() ? Series.empty() : toSeries(byDate);
    }

    private static Series toSeries(TreeMap<String, Double> byDate) {
        return new Series(new ArrayList<>(byDate.keySet()), byDate.values().stream().mapToDouble(Double::doubleValue).toArray());
    }
}
