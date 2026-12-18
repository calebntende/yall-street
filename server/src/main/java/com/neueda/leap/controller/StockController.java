package com.neueda.leap.controller;

import com.neueda.leap.exception.StockException;
import com.neueda.leap.exception.StockException.Code;
import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.Company;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.MarketDataProvider;
import com.neueda.leap.service.MarketDataProvider.StockFundamentals;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.service.MarketDataProvider.Point;
import com.neueda.leap.fauxnance.SymbolTracker;
import com.neueda.leap.fauxnance.TickLog;
import com.neueda.leap.fauxnance.VisibleSymbols;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/yall/stocks")
public class StockController {

    private static final Set<String> RANGES = Set.of("1D", "1W", "1M", "3M", "6M", "1Y", "5Y", "10Y", "ALL");
    private static final Pattern SYMBOL = Pattern.compile("[A-Z.\\-]{1,10}");

    private final UserRepository userRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final PortfolioPositionRepository positionRepository;
    private final MarketQuoteRepository marketQuoteRepository;
    private final CompanyRepository companyRepository;
    private final MarketHoursService marketHoursService;
    private final MarketDataProvider marketDataProvider;
    private final TickLog tickLog;
    private final SymbolTracker symbolTracker;
    private final VisibleSymbols visibleSymbols;

    public StockController(
            UserRepository userRepository,
            AccountBalanceRepository accountBalanceRepository,
            PortfolioPositionRepository positionRepository,
            MarketQuoteRepository marketQuoteRepository,
            CompanyRepository companyRepository,
            MarketHoursService marketHoursService,
            MarketDataProvider marketDataProvider,
            TickLog tickLog,
            SymbolTracker symbolTracker,
            VisibleSymbols visibleSymbols) {
        this.userRepository = userRepository;
        this.accountBalanceRepository = accountBalanceRepository;
        this.positionRepository = positionRepository;
        this.marketQuoteRepository = marketQuoteRepository;
        this.companyRepository = companyRepository;
        this.marketHoursService = marketHoursService;
        this.marketDataProvider = marketDataProvider;
        this.tickLog = tickLog;
        this.symbolTracker = symbolTracker;
        this.visibleSymbols = visibleSymbols;
    }

    @GetMapping
    public List<CompanySummary> companies() {
        return companyRepository.findAllByOrderBySymbol().stream()
                .map(company -> new CompanySummary(company.getSymbol(), company.getName(), company.getExchange()))
                .toList();
    }

    @GetMapping("/{symbol}")
    public StockDetail detail(@PathVariable String symbol, Authentication authentication) {
        MarketQuote quote = quote(symbol);
        User user = userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Optional<Company> company = companyRepository.findById(quote.getSymbol());
        double price = quote.getCurrentPrice().doubleValue();
        double previousClose = quote.getSessionOpenPrice().doubleValue();
        ZonedDateTime asOf = quote.getPriceAsOf().atZone(MarketHoursService.MARKET_ZONE);
        MarketHoursService.Session session = marketHoursService.latestSession(ZonedDateTime.now(MarketHoursService.MARKET_ZONE));

        List<Point> intraday = series(quote, "1D").traded();
        List<Point> year = series(quote, "1Y").points();
        StockFundamentals fundamentals = marketDataProvider.fundamentals(quote.getSymbol())
                .orElse(new StockFundamentals(null, null, null, null, null));

        BigDecimal cash = accountBalanceRepository.findById(user.getId())
                .map(AccountBalance::getCashBalance).orElse(BigDecimal.ZERO);
        BigDecimal shares = positionRepository.findAllByUserId(user.getId()).stream()
                .filter(position -> position.getSymbol().equals(quote.getSymbol()))
                .map(position -> position.getQuantity())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal change = scale(price - previousClose);
        BigDecimal changePercent = previousClose == 0 ? null : scale((price - previousClose) / previousClose * 100);
        return new StockDetail(
                quote.getSymbol(),
                company.map(Company::getName).orElse(quote.getSymbol()),
                company.map(Company::getExchange).orElse(null),
                "USD",
                quote.getCurrentPrice(),
                scale(previousClose),
                change,
                changePercent,
                asOf.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                marketHoursService.isMarketOpenNow(),
                quote.getSource(),
                intraday.get(0).value(),
                extreme(intraday, true),
                extreme(intraday, false),
                extreme(year, true),
                extreme(year, false),
                fundamentals.marketCap(), fundamentals.peRatio(), fundamentals.volume(),
                fundamentals.dividendYield(), fundamentals.quarterlyDividend(),
                session.open().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                session.close().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                cash,
                shares);
    }

    @GetMapping("/{symbol}/history")
    public StockHistory history(@PathVariable String symbol, @RequestParam(defaultValue = "1D") String range) {
        String normalizedRange = range.toUpperCase(Locale.ROOT);
        if (!RANGES.contains(normalizedRange)) {
            throw new StockException(Code.INVALID_RANGE, HttpStatus.BAD_REQUEST,
                    "Unsupported chart range.", "Use one of " + String.join(", ", List.of("1D", "1W", "1M", "3M", "6M", "1Y", "5Y", "10Y", "ALL")) + ".");
        }
        MarketQuote quote = quote(symbol);
        Series series = series(quote, normalizedRange);
        return new StockHistory(quote.getSymbol(), normalizedRange, series.source(), series.points());
    }

    /** {@code traded} excludes the synthetic anchor at the open, so stats such as open/high/low stay truthful. */
    private record Series(List<Point> points, String source, List<Point> traded) {
        Series(List<Point> points, String source) {
            this(points, source, points);
        }
    }

    // 1D is built from this session's real and smoothed ticks; longer ranges come from Fauxnance daily candles.
    private Series series(MarketQuote quote, String range) {
        ZonedDateTime asOf = quote.getPriceAsOf().atZone(MarketHoursService.MARKET_ZONE);
        if (range.equals("1D")) {
            MarketHoursService.Session session = marketHoursService.latestSession(ZonedDateTime.now(MarketHoursService.MARKET_ZONE));
            return sessionSeries(quote, session, asOf);
        }
        Optional<List<Point>> external = marketDataProvider.history(quote.getSymbol(), range);
        if (external.isPresent() && !external.get().isEmpty()) return new Series(external.get(), "FAUXNANCE");
        return new Series(List.of(point(asOf, quote.getCurrentPrice())), "UNAVAILABLE");
    }

    // Always spans the whole session: ticks outside 9:30-close are dropped and the line is anchored at the open,
    // so it starts at 9:30 ET no matter when the symbol was first searched or ticked.
    private Series sessionSeries(MarketQuote quote, MarketHoursService.Session session, ZonedDateTime asOf) {
        Instant open = session.open().toInstant();
        Instant close = session.close().toInstant();
        List<Point> traded = new ArrayList<>(tickLog.session(quote.getSymbol(), session.open().toLocalDate()).stream()
                .filter(p -> {
                    Instant t = ZonedDateTime.parse(p.timestamp()).toInstant();
                    return !t.isBefore(open) && !t.isAfter(close);
                })
                .toList());
        if (traded.isEmpty()) {
            ZonedDateTime last = asOf.toInstant().isAfter(close) ? session.close() : asOf;
            if (!last.toInstant().isBefore(open)) traded.add(point(last, quote.getCurrentPrice()));
        }
        List<Point> points = new ArrayList<>(traded);
        if (points.isEmpty() || ZonedDateTime.parse(points.get(0).timestamp()).toInstant().isAfter(open)) {
            points.add(0, point(session.open(), quote.getSessionOpenPrice()));
        }
        if (traded.isEmpty()) traded = List.of(points.get(0));
        return new Series(List.copyOf(points), quote.getSource(), List.copyOf(traded));
    }

    private static Point point(ZonedDateTime time, BigDecimal value) {
        return new Point(time.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), value);
    }

    private MarketQuote quote(String symbol) {
        String normalized = symbol.toUpperCase(Locale.ROOT);
        if (!SYMBOL.matcher(normalized).matches()) {
            throw new StockException(Code.INVALID_SYMBOL, HttpStatus.BAD_REQUEST,
                    "Invalid ticker symbol.", "Symbols are 1-10 characters: letters, '.' or '-'.");
        }
        visibleSymbols.touch(List.of(normalized));
        return marketQuoteRepository.findById(normalized)
                .or(() -> symbolTracker.track(normalized))
                .orElseThrow(() -> new StockException(Code.SYMBOL_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "No quote found for " + normalized + ".", "The symbol is not available from the market-data provider."));
    }

    private static BigDecimal extreme(List<Point> points, boolean max) {
        Comparator<Point> order = Comparator.comparing(Point::value);
        return (max ? points.stream().max(order) : points.stream().min(order)).orElseThrow().value();
    }

    private static BigDecimal scale(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
    }

    public record CompanySummary(String symbol, String name, String exchange) {}

    public record StockDetail(
            String symbol, String companyName, String exchange, String currency,
            BigDecimal price, BigDecimal previousClose, BigDecimal change, BigDecimal changePercent,
            String priceAsOf, boolean marketOpen, String dataSource,
            BigDecimal open, BigDecimal dayHigh, BigDecimal dayLow,
            BigDecimal week52High, BigDecimal week52Low,
            BigDecimal marketCap, BigDecimal peRatio, BigDecimal volume,
            BigDecimal dividendYield, BigDecimal quarterlyDividend,
            String sessionOpen, String sessionClose,
            BigDecimal cashBalance, BigDecimal sharesOwned) {}

    public record StockHistory(String symbol, String range, String dataSource, List<Point> points) {}
}
