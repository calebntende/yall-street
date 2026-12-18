package com.neueda.leap.controller;

import com.neueda.leap.fauxnance.ApiBudget;
import com.neueda.leap.fauxnance.FauxnanceClient;
import com.neueda.leap.service.MarketHoursService;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tells the UI whether prices are live-ish, delayed, or frozen because the daily API budget is spent. */
@RestController
@RequestMapping("/yall/market-data")
public class MarketDataStatusController {

    private final ApiBudget budget;
    private final FauxnanceClient client;
    private final MarketHoursService marketHours;

    public MarketDataStatusController(ApiBudget budget, FauxnanceClient client, MarketHoursService marketHours) {
        this.budget = budget;
        this.client = client;
        this.marketHours = marketHours;
    }

    @GetMapping("/status")
    public Status status() {
        ApiBudget.Snapshot snapshot = budget.snapshot();
        return new Status(
                client.configured(), marketHours.isMarketOpenNow(), snapshot.used(), snapshot.cap(),
                snapshot.reached(), snapshot.authFailed(),
                snapshot.blockedUntil().isAfter(Instant.now()) ? snapshot.blockedUntil().toString() : null);
    }

    public record Status(
            boolean configured, boolean marketOpen, int budgetUsed, int budgetCap,
            boolean budgetReached, boolean authFailed, String pausedUntil) {}
}
