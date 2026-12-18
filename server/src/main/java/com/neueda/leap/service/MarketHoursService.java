package com.neueda.leap.service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class MarketHoursService {

    public static final ZoneId MARKET_ZONE = ZoneId.of("America/New_York");
    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 30);
    private static final LocalTime REGULAR_MARKET_CLOSE = LocalTime.of(16, 0);
    private static final LocalTime EARLY_MARKET_CLOSE = LocalTime.of(13, 0);

    private final Clock clock;

    public MarketHoursService(Clock clock) {
        this.clock = clock;
    }

    public boolean isMarketOpenNow() {
        return isMarketOpenAt(ZonedDateTime.now(clock.withZone(MARKET_ZONE)));
    }

    public boolean isMarketOpenAt(ZonedDateTime instant) {
        ZonedDateTime now = instant.withZoneSameInstant(MARKET_ZONE);
        Session session = sessionFor(now.toLocalDate());
        LocalTime time = now.toLocalTime();
        return session.tradingDay()
                && !time.isBefore(MARKET_OPEN)
                && time.isBefore(session.close().toLocalTime());
    }

    public Session sessionFor(LocalDate date) {
        boolean tradingDay = isTradingDay(date);
        boolean earlyClose = tradingDay && isEarlyClose(date);
        return new Session(
                date.atTime(MARKET_OPEN).atZone(MARKET_ZONE),
                date.atTime(earlyClose ? EARLY_MARKET_CLOSE : REGULAR_MARKET_CLOSE).atZone(MARKET_ZONE),
                tradingDay,
                earlyClose);
    }

    /**
     * The session a 1D chart should show at {@code instant}: today's once it has opened, otherwise the most
     * recent completed trading session (pre-market, weekends, holidays). Always evaluated in America/New_York.
     */
    public Session latestSession(ZonedDateTime instant) {
        ZonedDateTime now = instant.withZoneSameInstant(MARKET_ZONE);
        LocalDate date = now.toLocalDate();
        Session session = sessionFor(date);
        if (session.tradingDay() && !now.isBefore(session.open())) return session;
        for (int i = 0; i < 10; i++) {
            date = date.minusDays(1);
            session = sessionFor(date);
            if (session.tradingDay()) return session;
        }
        return session;
    }

    public boolean isWithinSessionIncludingClose(ZonedDateTime time) {
        Session session = sessionFor(time.toLocalDate());
        return session.tradingDay()
                && !time.toLocalTime().isBefore(MARKET_OPEN)
                && !time.toLocalTime().isAfter(session.close().toLocalTime());
    }

    public LocalDate nextTradingDay(LocalDate date) {
        LocalDate next = date.plusDays(1);
        while (!isTradingDay(next)) next = next.plusDays(1);
        return next;
    }

    private boolean isTradingDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return false;
        return !marketHolidays(date.getYear()).contains(date)
                && !marketHolidays(date.getYear() - 1).contains(date)
                && !marketHolidays(date.getYear() + 1).contains(date);
    }

    private boolean isEarlyClose(LocalDate date) {
        LocalDate thanksgiving = date.withMonth(Month.NOVEMBER.getValue())
                .with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY));
        if (date.equals(thanksgiving.plusDays(1))) return true;
        if (date.equals(LocalDate.of(date.getYear(), Month.DECEMBER, 24))) return true;

        LocalDate independenceDay = LocalDate.of(date.getYear(), Month.JULY, 4);
        LocalDate preIndependenceSession = independenceDay.minusDays(1);
        while (!isTradingDay(preIndependenceSession)) preIndependenceSession = preIndependenceSession.minusDays(1);
        return date.equals(preIndependenceSession);
    }

    private Set<LocalDate> marketHolidays(int year) {
        Set<LocalDate> holidays = new HashSet<>();
        addObservedFixedHoliday(holidays, LocalDate.of(year, Month.JANUARY, 1));
        holidays.add(LocalDate.of(year, Month.JANUARY, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.MONDAY)));
        holidays.add(LocalDate.of(year, Month.FEBRUARY, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.MONDAY)));
        holidays.add(goodFriday(year));
        holidays.add(LocalDate.of(year, Month.MAY, 31)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
        if (year >= 2022) addObservedFixedHoliday(holidays, LocalDate.of(year, Month.JUNE, 19));
        addObservedFixedHoliday(holidays, LocalDate.of(year, Month.JULY, 4));
        holidays.add(LocalDate.of(year, Month.SEPTEMBER, 1)
                .with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY)));
        holidays.add(LocalDate.of(year, Month.NOVEMBER, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY)));
        addObservedFixedHoliday(holidays, LocalDate.of(year, Month.DECEMBER, 25));
        return holidays;
    }

        private void addObservedFixedHoliday(Set<LocalDate> holidays, LocalDate holiday) {
        holidays.add(holiday);
        if (holiday.getDayOfWeek() == DayOfWeek.SATURDAY) holidays.add(holiday.minusDays(1));
        if (holiday.getDayOfWeek() == DayOfWeek.SUNDAY) holidays.add(holiday.plusDays(1));
    }

    private LocalDate goodFriday(int year) {
        int a = year % 19;
        int b = year / 100;
        int c = year % 100;
        int d = b / 4;
        int e = b % 4;
        int f = (b + 8) / 25;
        int g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4;
        int k = c % 4;
        int l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int month = (h + l - 7 * m + 114) / 31;
        int day = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(year, month, day).minusDays(2);
    }

    public record Session(ZonedDateTime open, ZonedDateTime close, boolean tradingDay, boolean earlyClose) {}
}
