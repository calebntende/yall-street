package com.neueda.leap.fauxnance;

import com.neueda.leap.service.MarketDataProvider.Point;
import com.neueda.leap.service.MarketHoursService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import org.springframework.stereotype.Component;

/** In-memory intraday series for the current session, built from real and synthetic ticks (one point per 10 s). */
@Component
public class TickLog {

    private static final long MIN_GAP_SECONDS = 10;

    private record Entry(ZonedDateTime time, BigDecimal value) {}

    private static final class Day {
        final LocalDate date;
        final List<Entry> entries = new ArrayList<>();

        Day(LocalDate date) {
            this.date = date;
        }
    }

    private static final int DAYS_KEPT = 3;

    // Keyed by symbol, then trading date, so a new day never overwrites or masquerades as an earlier one.
    private final Map<String, ConcurrentSkipListMap<LocalDate, Day>> days = new ConcurrentHashMap<>();

    public void record(String symbol, ZonedDateTime time, BigDecimal value) {
        ConcurrentSkipListMap<LocalDate, Day> byDate = days.computeIfAbsent(symbol, key -> new ConcurrentSkipListMap<>());
        Day day = byDate.computeIfAbsent(time.toLocalDate(), Day::new);
        while (byDate.size() > DAYS_KEPT) byDate.pollFirstEntry();
        synchronized (day) {
            if (!day.entries.isEmpty()) {
                Entry last = day.entries.get(day.entries.size() - 1);
                if (time.toEpochSecond() - last.time.toEpochSecond() < MIN_GAP_SECONDS) return;
            }
            day.entries.add(new Entry(time, value));
        }
    }

    public List<Point> session(String symbol, LocalDate date) {
        ConcurrentSkipListMap<LocalDate, Day> byDate = days.get(symbol);
        Day day = byDate == null ? null : byDate.get(date);
        if (day == null) return List.of();
        synchronized (day) {
            return day.entries.stream()
                    .map(entry -> new Point(entry.time.withZoneSameInstant(MarketHoursService.MARKET_ZONE)
                            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), entry.value))
                    .toList();
        }
    }
}
