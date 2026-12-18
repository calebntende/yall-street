package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.neueda.leap.service.MarketHoursService.Session;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class MarketHoursServiceTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private final MarketHoursService service = new MarketHoursService(java.time.Clock.systemUTC());

    private static ZonedDateTime at(String iso, ZoneId zone) {
        return ZonedDateTime.parse(iso + "[" + zone + "]");
    }

    private void assertSession(Session session, String date, String openUtc, String closeUtc) {
        assertEquals(LocalDate.parse(date), session.open().toLocalDate());
        assertEquals(java.time.Instant.parse(openUtc), session.open().toInstant());
        assertEquals(java.time.Instant.parse(closeUtc), session.close().toInstant());
    }

    @Test
    void duringTheSessionShowsTodayFromTheOpen() {
        // Wed 2024-06-12 2:30 PM EDT (UTC-4)
        assertSession(service.latestSession(at("2024-06-12T14:30:00-04:00", NY)),
                "2024-06-12", "2024-06-12T13:30:00Z", "2024-06-12T20:00:00Z");
    }

    @Test
    void usesNewYorkTimeRegardlessOfTheCallersZone() {
        // 2:30 PM EDT is 18:30 UTC and 11:30 PM in Tokyo, which is already the next calendar day there.
        assertSession(service.latestSession(at("2024-06-13T03:30:00+09:00", ZoneId.of("Asia/Tokyo"))),
                "2024-06-12", "2024-06-12T13:30:00Z", "2024-06-12T20:00:00Z");
    }

    @Test
    void preMarketShowsThePreviousSession() {
        assertSession(service.latestSession(at("2024-06-12T08:00:00-04:00", NY)),
                "2024-06-11", "2024-06-11T13:30:00Z", "2024-06-11T20:00:00Z");
    }

    @Test
    void afterHoursKeepsTodaysFullSession() {
        assertSession(service.latestSession(at("2024-06-12T19:00:00-04:00", NY)),
                "2024-06-12", "2024-06-12T13:30:00Z", "2024-06-12T20:00:00Z");
    }

    @Test
    void weekendShowsFriday() {
        assertSession(service.latestSession(at("2024-06-15T11:00:00-04:00", NY)),
                "2024-06-14", "2024-06-14T13:30:00Z", "2024-06-14T20:00:00Z");
    }

    @Test
    void holidayShowsThePriorTradingDay() {
        // Juneteenth 2024 (Wed) is closed.
        assertSession(service.latestSession(at("2024-06-19T12:00:00-04:00", NY)),
                "2024-06-18", "2024-06-18T13:30:00Z", "2024-06-18T20:00:00Z");
    }

    @Test
    void handlesStandardTimeAndEarlyClose() {
        // January is EST (UTC-5): 9:30 ET = 14:30Z.
        assertSession(service.latestSession(at("2024-01-10T15:00:00-05:00", NY)),
                "2024-01-10", "2024-01-10T14:30:00Z", "2024-01-10T21:00:00Z");
        // Day after Thanksgiving closes at 1 PM ET.
        assertSession(service.latestSession(at("2024-11-29T14:00:00-05:00", NY)),
                "2024-11-29", "2024-11-29T14:30:00Z", "2024-11-29T18:00:00Z");
    }

    private static MarketHoursService at(String instant) {
        return new MarketHoursService(java.time.Clock.fixed(java.time.Instant.parse(instant), java.time.ZoneOffset.UTC));
    }

    @Test
    void isMarketOpenNowFollowsTheInjectedClock() {
        // Wed 2024-06-12: 10:00 EDT is open, 16:00 EDT is closed, Saturday is closed.
        org.junit.jupiter.api.Assertions.assertTrue(at("2024-06-12T14:00:00Z").isMarketOpenNow());
        org.junit.jupiter.api.Assertions.assertFalse(at("2024-06-12T20:00:00Z").isMarketOpenNow());
        org.junit.jupiter.api.Assertions.assertFalse(at("2024-06-15T15:00:00Z").isMarketOpenNow());
    }
}
