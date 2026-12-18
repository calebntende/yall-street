package com.neueda.leap.controller;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.AccountValueHistory;
import com.neueda.leap.model.IntradayAccountValueHistory;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.TradeHistory;
import com.neueda.leap.model.User;
import com.neueda.leap.model.WatchlistSymbol;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.AccountValueHistoryRepository;
import com.neueda.leap.repository.IntradayAccountValueHistoryRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.TradeHistoryRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.repository.WatchlistSymbolRepository;
import com.neueda.leap.fauxnance.VisibleSymbols;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.service.WeeklyAccountValueService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.validation.annotation.Validated;

@Validated
@RestController
@RequestMapping("/yall/home")
public class HomeController {

        private static final Set<String> CHART_RANGES = Set.of("1D", "1W", "1M", "3M", "6M", "YTD", "1Y", "5Y", "10Y", "ALL");

    private static final List<MarketIndex> MARKET_INDICES = List.of(
            new MarketIndex("NASDAQ", "Nasdaq Composite", null, null, "TODO"),
            new MarketIndex("DJIA", "Dow Jones Industrial Average", null, null, "TODO"),
            new MarketIndex("SPX", "S&P 500", null, null, "TODO"));

    private final UserRepository userRepository;
        private final AccountBalanceRepository accountBalanceRepository;
        private final PortfolioPositionRepository positionRepository;
    private final WatchlistSymbolRepository watchlistRepository;
        private final MarketQuoteRepository marketQuoteRepository;
        private final AccountValueHistoryRepository accountValueHistoryRepository;
        private final IntradayAccountValueHistoryRepository intradayHistoryRepository;
        private final TradeHistoryRepository tradeHistoryRepository;
        private final MarketHoursService marketHoursService;
        private final WeeklyAccountValueService weeklyAccountValueService;
        private final VisibleSymbols visibleSymbols;

    public HomeController(
                        UserRepository userRepository,
                        AccountBalanceRepository accountBalanceRepository,
                        PortfolioPositionRepository positionRepository,
                        WatchlistSymbolRepository watchlistRepository,
                        MarketQuoteRepository marketQuoteRepository,
                        AccountValueHistoryRepository accountValueHistoryRepository,
                        IntradayAccountValueHistoryRepository intradayHistoryRepository,
                        TradeHistoryRepository tradeHistoryRepository,
                        MarketHoursService marketHoursService,
                        WeeklyAccountValueService weeklyAccountValueService,
                        VisibleSymbols visibleSymbols) {
        this.userRepository = userRepository;
                this.accountBalanceRepository = accountBalanceRepository;
                this.positionRepository = positionRepository;
        this.watchlistRepository = watchlistRepository;
                this.marketQuoteRepository = marketQuoteRepository;
                this.accountValueHistoryRepository = accountValueHistoryRepository;
                this.intradayHistoryRepository = intradayHistoryRepository;
                this.tradeHistoryRepository = tradeHistoryRepository;
                this.marketHoursService = marketHoursService;
                this.weeklyAccountValueService = weeklyAccountValueService;
                this.visibleSymbols = visibleSymbols;
    }

    @GetMapping
    public HomeResponse home(
            Authentication authentication,
            @RequestParam(defaultValue = "true") boolean includeChartHistory,
            @RequestParam(defaultValue = "5") @Positive @Max(1000) int positionLimit) {
        User user = userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return homeFor(user, includeChartHistory, positionLimit);
    }

    public HomeResponse homeFor(User user, boolean includeChartHistory) {
        return homeFor(user, includeChartHistory, 5);
    }

    public HomeResponse homeFor(User user, boolean includeChartHistory, int positionLimit) {
        AccountBalance accountBalance = accountBalanceRepository.findById(user.getId()).orElse(null);
        BigDecimal cashBalance = accountBalance == null
                ? BigDecimal.ZERO : accountBalance.getCashBalance();
        BigDecimal inceptionValue = accountBalance == null
                ? BigDecimal.ZERO : accountBalance.getInceptionValue();

        List<PortfolioPosition> allPositions = positionRepository.findAllByUserId(user.getId());
        List<WatchlistSymbol> watchlistEntries = watchlistRepository
                .findAllByUserIdOrderByIdDesc(user.getId());
        Set<String> symbols = allPositions.stream()
                .map(PortfolioPosition::getSymbol)
                .collect(Collectors.toSet());
        watchlistEntries.stream().map(WatchlistSymbol::getSymbol).forEach(symbols::add);
        visibleSymbols.touch(symbols);
        Map<String, MarketQuote> quotesBySymbol = marketQuoteRepository
                .findAllBySymbolIn(symbols).stream()
                .collect(Collectors.toMap(MarketQuote::getSymbol, Function.identity()));

        boolean valuationComplete = allPositions.stream()
                .allMatch(position -> quotesBySymbol.containsKey(position.getSymbol()));
        BigDecimal equityValue = valuationComplete
                ? allPositions.stream()
                        .map(position -> marketValue(position, quotesBySymbol.get(position.getSymbol())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .setScale(4, RoundingMode.HALF_UP)
                : null;
        BigDecimal currentTotalAccountValue = equityValue == null
                ? null
                : cashBalance.add(equityValue).setScale(4, RoundingMode.HALF_UP);

        ZonedDateTime now = ZonedDateTime.now(MarketHoursService.MARKET_ZONE);
        MarketHoursService.Session marketSession = marketHoursService.sessionFor(now.toLocalDate());
        boolean previousCloseComplete = allPositions.stream()
                .allMatch(position -> quotesBySymbol.containsKey(position.getSymbol()));
        BigDecimal previousCloseAccountValue = previousCloseComplete
                ? cashBalance.add(allPositions.stream()
                        .map(position -> {
                            MarketQuote quote = quotesBySymbol.get(position.getSymbol());
                            BigDecimal closingPrice = quote.getSessionDate().equals(now.toLocalDate())
                                    ? quote.getSessionOpenPrice() : quote.getCurrentPrice();
                            return position.getQuantity().multiply(closingPrice);
                        })
                        .reduce(BigDecimal.ZERO, BigDecimal::add))
                        .setScale(4, RoundingMode.HALF_UP)
                : null;

        // The dashboard displays up to positionLimit positions; equityValue above includes all holdings.
        List<CurrentPosition> currentPositions = allPositions.stream()
                .sorted(Comparator.comparing(PortfolioPosition::getId))
                .limit(positionLimit)
                .map(position -> currentPosition(position, quotesBySymbol.get(position.getSymbol())))
                .toList();

        List<AccountValuePoint> accountValueHistory = includeChartHistory
                ? accountValueHistoryRepository.findTop90ByUserIdOrderByRecordedAtDesc(user.getId()).stream()
                        .sorted(Comparator.comparing(AccountValueHistory::getRecordedAt))
                        .map(HomeController::accountValuePoint)
                        .toList()
                : List.of();

        List<AccountValuePoint> intradayAccountValueHistory = includeChartHistory && marketSession.tradingDay()
                ? intradayHistoryRepository.findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
                                user.getId(), marketSession.open().toLocalDateTime(), marketSession.close().toLocalDateTime())
                        .stream()
                        .map(HomeController::intradayAccountValuePoint)
                        .toList()
                : List.of();

        WeeklyAccountValueService.WeeklyHistory weekly = includeChartHistory
                ? weeklyAccountValueService.weeklyHistory(user.getId(), now.toLocalDate())
                : new WeeklyAccountValueService.WeeklyHistory(List.of(), List.of());

        List<RecentTrade> recentTrades = tradeHistoryRepository
                .findTop10ByUserIdOrderByExecutedAtDesc(user.getId()).stream()
                .map(HomeController::recentTrade)
                .toList();

        // Replace the index placeholders with live values from a market-data provider.
        List<WatchlistStock> watchlist = watchlistEntries.stream()
                .map(item -> {
                    MarketQuote quote = quotesBySymbol.get(item.getSymbol());
                    return new WatchlistStock(
                            item.getSymbol(),
                            quote == null ? null : quote.getCurrentPrice(),
                            quote == null ? null : quote.getDailyChangePercent(),
                            quote == null ? "NO_QUOTE" : quote.getSource(),
                            quote == null ? null : marketTimestamp(quote.getPriceAsOf()));
                })
                .toList();
        String marketDataAsOf = quotesBySymbol.values().stream()
                .map(MarketQuote::getPriceAsOf)
                .max(Comparator.naturalOrder())
                .map(HomeController::marketTimestamp)
                .orElse(null);

        // TODO: Populate menu actions when the home-page navigation is defined.
        return new HomeResponse(
                user.getUsername(),
                cashBalance,
                equityValue,
                currentTotalAccountValue,
                inceptionValue,
                valuationComplete,
                currentPositions,
                allPositions.size() > positionLimit,
                marketHoursService.isMarketOpenNow(),
                accountValueHistory,
                recentTrades,
                MARKET_INDICES,
                watchlist,
                List.of(),
                intradayAccountValueHistory,
                marketSession.open().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                marketSession.close().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                previousCloseAccountValue,
                marketSession.tradingDay(),
                marketSession.earlyClose(),
                marketDataAsOf,
                weekly.points().stream().map(point -> new AccountValuePoint(
                        point.recordedAt().atZone(MarketHoursService.MARKET_ZONE)
                                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                        point.cashBalance(), point.equityValue(), point.totalAccountValue())).toList(),
                weekly.sessions().stream().map(session -> new SessionWindow(
                        session.open().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                        session.close().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))).toList());
    }

    @GetMapping("/chart-history")
    public ChartHistoryResponse chartHistory(
            Authentication authentication,
            @RequestParam(defaultValue = "1D") String range) {
        User user = userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return chartHistoryFor(user, range);
    }

    public ChartHistoryResponse chartHistoryFor(User user, String range) {
        String normalizedRange = range.toUpperCase(Locale.ROOT);
        if (!CHART_RANGES.contains(normalizedRange)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported chart range.");
        }

        if (normalizedRange.equals("1D")) {
            MarketHoursService.Session session = marketHoursService.sessionFor(
                    ZonedDateTime.now(MarketHoursService.MARKET_ZONE).toLocalDate());
            List<AccountValuePoint> points = session.tradingDay()
                    ? intradayHistoryRepository.findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(
                                    user.getId(), session.open().toLocalDateTime(), session.close().toLocalDateTime())
                            .stream().map(HomeController::intradayAccountValuePoint).toList()
                    : List.of();
            return new ChartHistoryResponse(normalizedRange, points, List.of());
        }

        if (normalizedRange.equals("1W")) {
            WeeklyAccountValueService.WeeklyHistory weekly = weeklyAccountValueService
                    .weeklyHistory(user.getId(), ZonedDateTime.now(MarketHoursService.MARKET_ZONE).toLocalDate());
            List<AccountValuePoint> points = weekly.points().stream().map(point -> new AccountValuePoint(
                    point.recordedAt().atZone(MarketHoursService.MARKET_ZONE)
                            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                    point.cashBalance(), point.equityValue(), point.totalAccountValue())).toList();
            List<SessionWindow> sessions = weekly.sessions().stream().map(session -> new SessionWindow(
                    session.open().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                    session.close().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))).toList();
            return new ChartHistoryResponse(normalizedRange, points, sessions);
        }

        List<AccountValuePoint> points = accountValueHistoryRepository
                .findTop90ByUserIdOrderByRecordedAtDesc(user.getId()).stream()
                .sorted(Comparator.comparing(AccountValueHistory::getRecordedAt))
                .map(HomeController::accountValuePoint)
                .toList();
        return new ChartHistoryResponse(normalizedRange, points, List.of());
    }

    private static BigDecimal marketValue(PortfolioPosition position, MarketQuote quote) {
        return position.getQuantity().multiply(quote.getCurrentPrice())
                .setScale(4, RoundingMode.HALF_UP);
    }

    private static CurrentPosition currentPosition(PortfolioPosition position, MarketQuote quote) {
        return new CurrentPosition(
                position.getSymbol(),
                position.getQuantity(),
                position.getAveragePrice(),
                quote == null ? null : quote.getCurrentPrice(),
                quote == null ? null : marketValue(position, quote),
                quote == null ? null : quote.getDailyChangePercent(),
                                quote == null ? null : marketTimestamp(quote.getPriceAsOf()));
    }

        private static String marketTimestamp(java.time.LocalDateTime value) {
                return value.atZone(MarketHoursService.MARKET_ZONE)
                                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        }

    private static AccountValuePoint accountValuePoint(AccountValueHistory history) {
        return new AccountValuePoint(
                history.getRecordedAt().atZone(MarketHoursService.MARKET_ZONE)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                history.getCashBalance(), history.getEquityValue(),
                history.getTotalAccountValue());
    }

    private static AccountValuePoint intradayAccountValuePoint(IntradayAccountValueHistory history) {
        return new AccountValuePoint(
                history.getRecordedAt().atZone(MarketHoursService.MARKET_ZONE)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                history.getCashBalance(), history.getEquityValue(), history.getTotalAccountValue());
    }

    private static RecentTrade recentTrade(TradeHistory trade) {
        return new RecentTrade(trade.getId(), trade.getSide(), trade.getSymbol(), trade.getQuantity(),
                trade.getUnitPrice(), trade.getTotalValue(), trade.getExecutedAt());
    }

    public record HomeResponse(
            String accountName,
            BigDecimal cashBalance,
            BigDecimal equityValue,
            BigDecimal currentTotalAccountValue,
            BigDecimal inceptionValue,
            boolean valuationComplete,
            List<CurrentPosition> currentPositions,
            boolean positionsTruncated,
            boolean marketOpen,
            List<AccountValuePoint> accountValueHistory,
            List<RecentTrade> recentTrades,
            List<MarketIndex> marketCarousel,
            List<WatchlistStock> watchlist,
            List<HomeMenuItem> todoMenu,
            List<AccountValuePoint> intradayAccountValueHistory,
            String marketSessionOpen,
            String marketSessionClose,
            BigDecimal previousCloseAccountValue,
            boolean marketSessionTradingDay,
            boolean marketSessionEarlyClose,
            String marketDataAsOf,
            List<AccountValuePoint> weeklyAccountValueHistory,
            List<SessionWindow> weeklySessions) {}

    public record SessionWindow(String open, String close) {}

        public record ChartHistoryResponse(String range, List<AccountValuePoint> points, List<SessionWindow> sessions) {}

    public record CurrentPosition(
            String symbol,
            BigDecimal quantity,
            BigDecimal averagePrice,
            BigDecimal currentPrice,
            BigDecimal marketValue,
            BigDecimal dailyChangePercent,
            String priceAsOf) {}

    public record AccountValuePoint(
            String recordedAt,
            BigDecimal cashBalance,
            BigDecimal equityValue,
            BigDecimal totalAccountValue) {}

    public record RecentTrade(
            Long id,
            String side,
            String symbol,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal totalValue,
            java.time.LocalDateTime executedAt) {}

    public record MarketIndex(
            String code, String name, BigDecimal value, BigDecimal change, String status) {}

    public record WatchlistStock(
            String symbol, BigDecimal currentPrice, BigDecimal dailyChangePercent, String status, String priceAsOf) {}

    public record HomeMenuItem(String label, String route) {}
}