package com.neueda.leap.fauxnance;

import static com.neueda.leap.fauxnance.TestSupport.et;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.neueda.leap.fauxnance.ApiBudget.Purpose;
import com.neueda.leap.fauxnance.TestSupport.MemoryUsageStore;
import com.neueda.leap.fauxnance.TestSupport.MutableClock;
import com.neueda.leap.service.MarketHoursService;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ApiBudgetTest {

    private MutableClock clock;
    private MemoryUsageStore store;
    private ApiBudget budget;

    @BeforeEach
    void setUp() {
        // Wednesday 2026-11-25, mid-session.
        clock = new MutableClock(et(2026, 11, 25, 10, 0));
        store = new MemoryUsageStore();
        budget = new ApiBudget(new FauxnanceProperties(), store, new MarketHoursService(java.time.Clock.systemUTC()), clock);
    }

    @Test
    void allowsPollingDuringMarketHours() {
        assertTrue(budget.tryAcquire(Purpose.POLL));
        assertEquals(1, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void refusesPollingBeforeOpenAndAfterClose() {
        clock.set(et(2026, 11, 25, 9, 29));
        assertFalse(budget.tryAcquire(Purpose.POLL));
        clock.set(et(2026, 11, 25, 16, 0));
        assertFalse(budget.tryAcquire(Purpose.POLL));
        assertEquals(0, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void refusesPollingOnWeekends() {
        clock.set(et(2026, 11, 28, 11, 0));
        assertFalse(budget.tryAcquire(Purpose.POLL));
    }

    @Test
    void refusesPollingOnNyseHolidays() {
        clock.set(et(2026, 11, 26, 11, 0)); // Thanksgiving
        assertFalse(budget.tryAcquire(Purpose.POLL));
        clock.set(et(2026, 12, 25, 11, 0)); // Christmas
        assertFalse(budget.tryAcquire(Purpose.POLL));
    }

    @Test
    void onDemandCallsAreAllowedAfterHoursButStillCounted() {
        clock.set(et(2026, 11, 28, 11, 0));
        assertTrue(budget.tryAcquire(Purpose.ON_DEMAND));
        assertEquals(1, store.calls(LocalDate.of(2026, 11, 28)));
    }

    @Test
    void hardStopsAtTheDailyCap() {
        for (int i = 0; i < 1000; i++) assertTrue(budget.tryAcquire(Purpose.POLL), "call " + i);
        assertFalse(budget.tryAcquire(Purpose.POLL));
        assertFalse(budget.tryAcquire(Purpose.ON_DEMAND));
        assertTrue(budget.snapshot().reached());
        assertEquals(1000, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void storeNeverReservesMoreThanTheCapUnderConcurrency() throws Exception {
        java.time.LocalDate day = LocalDate.of(2026, 11, 25);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        java.util.concurrent.atomic.AtomicInteger granted = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            futures.add(pool.submit(() -> { if (store.tryIncrement(day, 1900)) granted.incrementAndGet(); }));
        }
        for (java.util.concurrent.Future<?> f : futures) f.get();
        pool.shutdown();
        assertEquals(1900, granted.get());
        assertEquals(1900, store.calls(day));
    }

    @Test
    void countersResetOnTheNextTradingDay() {
        for (int i = 0; i < 1000; i++) budget.tryAcquire(Purpose.POLL);
        assertFalse(budget.tryAcquire(Purpose.POLL));
        clock.set(et(2026, 11, 27, 10, 0));
        assertTrue(budget.tryAcquire(Purpose.POLL));
        assertEquals(1, budget.snapshot().used());
    }

    @Test
    void usesTheEasternDateForTheCounterKey() {
        clock.set(et(2026, 11, 25, 22, 0)); // already Nov 26 in UTC
        assertTrue(budget.tryAcquire(Purpose.ON_DEMAND));
        assertEquals(1, store.calls(LocalDate.of(2026, 11, 25)));
    }

    @Test
    void reconcileRaisesTheLocalCounterToTheServerValue() {
        budget.tryAcquire(Purpose.POLL);
        budget.reconcile(400);
        assertEquals(400, budget.snapshot().used());
        budget.reconcile(10);
        assertEquals(400, budget.snapshot().used());
    }

    @Test
    void backOffPausesCallsUntilItExpires() {
        budget.backOff(Duration.ofMinutes(1));
        assertFalse(budget.tryAcquire(Purpose.POLL));
        clock.advance(Duration.ofSeconds(61));
        assertTrue(budget.tryAcquire(Purpose.POLL));
    }

    @Test
    void rejectedKeyStopsSpendingCallsForTheDay() {
        budget.markAuthFailed();
        assertFalse(budget.tryAcquire(Purpose.POLL));
        clock.set(et(2026, 11, 27, 10, 0));
        assertTrue(budget.tryAcquire(Purpose.POLL));
    }
}
