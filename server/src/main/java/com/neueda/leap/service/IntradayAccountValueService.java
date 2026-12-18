package com.neueda.leap.service;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.AccountValueHistory;
import com.neueda.leap.model.IntradayAccountValueHistory;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.AccountValueHistoryRepository;
import com.neueda.leap.repository.IntradayAccountValueHistoryRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores intraday portfolio valuations and a daily closing snapshot for each account. */
@Service
public class IntradayAccountValueService {

    private final UserRepository userRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final AccountValueHistoryRepository dailyHistoryRepository;
    private final PortfolioPositionRepository positionRepository;
    private final MarketQuoteRepository quoteRepository;
    private final IntradayAccountValueHistoryRepository historyRepository;
    private final MarketHoursService marketHoursService;

    public IntradayAccountValueService(
            UserRepository userRepository,
            AccountBalanceRepository accountBalanceRepository,
            AccountValueHistoryRepository dailyHistoryRepository,
            PortfolioPositionRepository positionRepository,
            MarketQuoteRepository quoteRepository,
            IntradayAccountValueHistoryRepository historyRepository,
            MarketHoursService marketHoursService) {
        this.userRepository = userRepository;
        this.accountBalanceRepository = accountBalanceRepository;
        this.dailyHistoryRepository = dailyHistoryRepository;
        this.positionRepository = positionRepository;
        this.quoteRepository = quoteRepository;
        this.historyRepository = historyRepository;
        this.marketHoursService = marketHoursService;
    }

    @Scheduled(cron = "0 * 9-16 * * MON-FRI", zone = "America/New_York")
    @Transactional
    public void captureSessionValues() {
        ZonedDateTime now = ZonedDateTime.now(MarketHoursService.MARKET_ZONE);
        if (!marketHoursService.isWithinSessionIncludingClose(now)) return;

        LocalDateTime timestamp = now.toLocalDateTime().withSecond(0).withNano(0);
        for (User user : userRepository.findAll()) {
            captureUserValue(user, timestamp);
        }
    }

    @Scheduled(cron = "0 1 13,16 * * MON-FRI", zone = "America/New_York")
    @Transactional
    public void captureDailyValues() {
        ZonedDateTime now = ZonedDateTime.now(MarketHoursService.MARKET_ZONE);
        MarketHoursService.Session session = marketHoursService.sessionFor(now.toLocalDate());
        if (!session.tradingDay() || now.isBefore(session.close())) return;

        LocalDateTime timestamp = session.close().toLocalDateTime();
        for (User user : userRepository.findAll()) {
            captureDailyValue(user, timestamp);
        }
    }

    private void captureUserValue(User user, LocalDateTime timestamp) {
        AccountValueSnapshot snapshot = accountValueFor(user);
        if (snapshot == null) return;
        historyRepository.upsert(user.getId(), snapshot.cashBalance(), snapshot.equityValue(),
                snapshot.totalAccountValue(), timestamp);
    }

    /** Records the user's current value for this minute, e.g. right after a fill. Returns false outside the session. */
    @Transactional
    public boolean captureNow(Long userId) {
        ZonedDateTime now = ZonedDateTime.now(MarketHoursService.MARKET_ZONE);
        if (!marketHoursService.isWithinSessionIncludingClose(now)) return false;
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) return false;
        captureUserValue(user, now.toLocalDateTime().withSecond(0).withNano(0));
        return true;
    }

    private void captureDailyValue(User user, LocalDateTime timestamp) {
        if (dailyHistoryRepository.existsByUserIdAndRecordedAt(user.getId(), timestamp)) return;
        AccountValueSnapshot snapshot = accountValueFor(user);
        if (snapshot == null) return;
        dailyHistoryRepository.save(new AccountValueHistory(
                user.getId(), snapshot.cashBalance(), snapshot.equityValue(), snapshot.totalAccountValue(), timestamp));
    }

    private AccountValueSnapshot accountValueFor(User user) {
        List<PortfolioPosition> positions = positionRepository.findAllByUserId(user.getId());
        Set<String> symbols = positions.stream()
                .map(PortfolioPosition::getSymbol)
                .collect(Collectors.toSet());
        Map<String, MarketQuote> quotes = symbols.isEmpty()
                ? Map.of()
                : quoteRepository.findAllBySymbolIn(symbols).stream()
                        .collect(Collectors.toMap(MarketQuote::getSymbol, Function.identity()));
        if (positions.stream().anyMatch(position -> !quotes.containsKey(position.getSymbol()))) return null;

        AccountBalance account = accountBalanceRepository.findById(user.getId()).orElse(null);
        BigDecimal cash = account == null ? BigDecimal.ZERO : account.getCashBalance();
        BigDecimal equity = positions.stream()
                .map(position -> position.getQuantity().multiply(quotes.get(position.getSymbol()).getCurrentPrice()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal total = cash.add(equity).setScale(4, RoundingMode.HALF_UP);
        return new AccountValueSnapshot(cash, equity, total);
    }

    private record AccountValueSnapshot(BigDecimal cashBalance, BigDecimal equityValue, BigDecimal totalAccountValue) {}
}
