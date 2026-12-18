package com.neueda.leap.fauxnance;

import com.neueda.leap.service.MarketHoursService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Component;

/**
 * The single gate every Fauxnance call must pass. It enforces the per-day cap (persisted, keyed by the
 * America/New_York date), market hours for background polling, and back-off after 401/429.
 */
@Component
public class ApiBudget {

    public enum Purpose {
        /** Scheduled quote polling: only Mon-Fri 9:30-16:00 ET, excluding NYSE holidays. */
        POLL,
        /** User-triggered or one-off calls (history, symbol check, first fill): any time, still capped. */
        ON_DEMAND
    }

    public record Snapshot(LocalDate day, int used, int cap, boolean reached, boolean authFailed, Instant blockedUntil) {}

    private final FauxnanceProperties properties;
    private final UsageStore store;
    private final MarketHoursService marketHours;
    private final Clock clock;
    private Instant blockedUntil = Instant.EPOCH;
    private LocalDate authFailedOn;

    public ApiBudget(FauxnanceProperties properties, UsageStore store, MarketHoursService marketHours, Clock clock) {
        this.properties = properties;
        this.store = store;
        this.marketHours = marketHours;
        this.clock = clock;
    }

    /** Reserves one call. Returns false (and spends nothing) when the call is not allowed right now. */
    public synchronized boolean tryAcquire(Purpose purpose) {
        ZonedDateTime now = now();
        LocalDate day = now.toLocalDate();
        if (day.equals(authFailedOn)) return false;
        if (now.toInstant().isBefore(blockedUntil)) return false;
        if (purpose == Purpose.POLL && !marketHours.isMarketOpenAt(now)) return false;
        return store.tryIncrement(day, properties.getDailyCap());
    }

    /** Aligns the local counter with the server's {@code usedToday} so other consumers of the key are counted. */
    public synchronized void reconcile(int serverUsedToday) {
        store.raiseTo(now().toLocalDate(), serverUsedToday);
    }

    public synchronized void backOff(Duration duration) {
        blockedUntil = clock.instant().plus(duration);
    }

    /** A rejected key stays rejected for the rest of the day, so we stop spending calls on it. */
    public synchronized void markAuthFailed() {
        authFailedOn = now().toLocalDate();
    }

    public synchronized Snapshot snapshot() {
        LocalDate day = now().toLocalDate();
        int used = store.calls(day);
        return new Snapshot(day, used, properties.getDailyCap(), used >= properties.getDailyCap(),
                day.equals(authFailedOn), blockedUntil);
    }

    private ZonedDateTime now() {
        return ZonedDateTime.ofInstant(clock.instant(), MarketHoursService.MARKET_ZONE);
    }
}
