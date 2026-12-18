package com.neueda.leap.service;

import com.neueda.leap.model.AccountValueHistory;
import com.neueda.leap.model.IntradayAccountValueHistory;
import com.neueda.leap.repository.AccountValueHistoryRepository;
import com.neueda.leap.repository.IntradayAccountValueHistoryRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Builds the 1W portfolio series: the last five trading sessions at 30-minute resolution. */
@Service
public class WeeklyAccountValueService {

    static final int SESSIONS = 5;
    static final long BUCKET_MINUTES = 30;

    private final IntradayAccountValueHistoryRepository intradayRepository;
    private final AccountValueHistoryRepository dailyRepository;
    private final MarketHoursService marketHoursService;

    public WeeklyAccountValueService(
            IntradayAccountValueHistoryRepository intradayRepository,
            AccountValueHistoryRepository dailyRepository,
            MarketHoursService marketHoursService) {
        this.intradayRepository = intradayRepository;
        this.dailyRepository = dailyRepository;
        this.marketHoursService = marketHoursService;
    }

    public WeeklyHistory weeklyHistory(Long userId, LocalDate today) {
        List<MarketHoursService.Session> sessions = lastSessions(today);
        if (sessions.isEmpty()) return new WeeklyHistory(List.of(), List.of());

        LocalDateTime from = sessions.get(0).open().toLocalDateTime();
        LocalDateTime to = sessions.get(sessions.size() - 1).close().toLocalDateTime();
        List<IntradayAccountValueHistory> intraday = intradayRepository
                .findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(userId, from, to);
        List<AccountValueHistory> daily = dailyRepository
                .findAllByUserIdAndRecordedAtBetweenOrderByRecordedAtAsc(userId, from.toLocalDate().atStartOfDay(),
                        to.toLocalDate().plusDays(1).atStartOfDay());

        List<WeeklyPoint> points = new ArrayList<>();
        for (MarketHoursService.Session session : sessions) {
            LocalDateTime open = session.open().toLocalDateTime();
            LocalDateTime close = session.close().toLocalDateTime();
            List<WeeklyPoint> sessionPoints = intraday.stream()
                    .filter(row -> !row.getRecordedAt().isBefore(open) && !row.getRecordedAt().isAfter(close))
                    .map(row -> new WeeklyPoint(row.getRecordedAt(), row.getCashBalance(), row.getEquityValue(),
                            row.getTotalAccountValue()))
                    .toList();
            if (sessionPoints.isEmpty()) {
                // No intraday capture for this session (server was down): use the closing snapshot, if any.
                daily.stream()
                        .filter(row -> row.getRecordedAt().toLocalDate().equals(open.toLocalDate()))
                        .reduce((first, second) -> second)
                        .ifPresent(row -> points.add(new WeeklyPoint(close, row.getCashBalance(), row.getEquityValue(),
                                row.getTotalAccountValue())));
            } else {
                points.addAll(downsample(sessionPoints, open));
            }
        }
        return new WeeklyHistory(points, sessions.stream()
                .map(session -> new WeeklySession(session.open(), session.close())).toList());
    }

    /** The last {@link #SESSIONS} trading sessions up to and including today, oldest first. */
    List<MarketHoursService.Session> lastSessions(LocalDate today) {
        List<MarketHoursService.Session> sessions = new ArrayList<>();
        LocalDate date = today;
        for (int guard = 0; sessions.size() < SESSIONS && guard < 30; guard++, date = date.minusDays(1)) {
            MarketHoursService.Session session = marketHoursService.sessionFor(date);
            if (session.tradingDay()) sessions.add(0, session);
        }
        return sessions;
    }

    /** Keeps the last row of every 30-minute bucket (measured from the open), so the newest value is never dropped. */
    static List<WeeklyPoint> downsample(List<WeeklyPoint> rows, LocalDateTime open) {
        List<WeeklyPoint> result = new ArrayList<>();
        long currentBucket = Long.MIN_VALUE;
        for (WeeklyPoint row : rows) {
            long bucket = Duration.between(open, row.recordedAt()).toMinutes() / BUCKET_MINUTES;
            if (bucket == currentBucket) result.set(result.size() - 1, row);
            else result.add(row);
            currentBucket = bucket;
        }
        return result;
    }

    public record WeeklyPoint(LocalDateTime recordedAt, BigDecimal cashBalance, BigDecimal equityValue,
            BigDecimal totalAccountValue) {}

    public record WeeklySession(ZonedDateTime open, ZonedDateTime close) {}

    public record WeeklyHistory(List<WeeklyPoint> points, List<WeeklySession> sessions) {}
}
