package com.neueda.leap.fauxnance;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;
import java.time.LocalDate;

final class TestSupport {

    private TestSupport() {}

    static final ZoneId ET = ZoneId.of("America/New_York");

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(ZonedDateTime start) {
            this.now = start.toInstant();
        }

        void set(ZonedDateTime time) { now = time.toInstant(); }
        void advance(Duration duration) { now = now.plus(duration); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static final class MemoryUsageStore implements UsageStore {
        final Map<LocalDate, Integer> days = new HashMap<>();

        @Override public int calls(LocalDate day) { return days.getOrDefault(day, 0); }
        @Override public synchronized boolean tryIncrement(LocalDate day, int cap) {
            if (days.getOrDefault(day, 0) >= cap) return false;
            days.merge(day, 1, Integer::sum);
            return true;
        }
        @Override public void raiseTo(LocalDate day, int calls) { days.merge(day, calls, Math::max); }
    }

    static ZonedDateTime et(int year, int month, int day, int hour, int minute) {
        return ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ET);
    }
}
