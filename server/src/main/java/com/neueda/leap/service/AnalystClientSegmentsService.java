package com.neueda.leap.service;

import com.neueda.leap.repository.ClientActivityProjectionRepository;
import com.neueda.leap.repository.ClientActivityProjectionRepository.AccountSnapshot;
import com.neueda.leap.repository.ClientActivityProjectionRepository.DailyClientActivity;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Aggregate client-segment measures for analysts; never exposes individual clients. */
@Service
public class AnalystClientSegmentsService {

    static final int ACTIVE_LOGIN_DAYS = 30;

    private final ClientActivityProjectionRepository repository;
    private final List<Long> accountSizeBandLimits;

    public AnalystClientSegmentsService(
            ClientActivityProjectionRepository repository,
            @Value("${app.analytics.account-size-bands:10000,50000,100000}") List<Long> accountSizeBandLimits) {
        this.repository = repository;
        this.accountSizeBandLimits = accountSizeBandLimits.stream().sorted().toList();
    }

    @Transactional(readOnly = true)
    public ClientSegmentsResponse clientSegments(int days) {
        return clientSegments(days, LocalDateTime.now());
    }

    ClientSegmentsResponse clientSegments(int days, LocalDateTime now) {
        AnalystAnalyticsService.requireSupportedRange(days);
        LocalDate toExclusive = LocalDate.now(MarketHoursService.MARKET_ZONE).plusDays(1);
        LocalDate from = toExclusive.minusDays(days);

        List<AccountSnapshot> accounts = repository.findAccountSnapshots(from, toExclusive, now);
        List<DailyClientActivity> daily = repository.findDailyBetween(from, toExclusive);

        long totalAccounts = accounts.size();
        long totalOrders = accounts.stream().mapToLong(AccountSnapshot::orders).sum();
        long activeTraders = accounts.stream().filter(account -> account.orders() > 0).count();
        double averageOrders = activeTraders == 0
                ? 0 : Math.round(totalOrders * 10.0 / activeTraders) / 10.0;

        return new ClientSegmentsResponse(
                from,
                toExclusive,
                totalAccounts,
                activeTraders,
                totalOrders,
                averageOrders,
                accountSize(accounts),
                engagement(accounts, now),
                tradingActivity(accounts),
                daily.stream()
                        .map(day -> new DailyPoint(day.date(), day.orders(), day.activeTraders()))
                        .toList());
    }

    private AccountSizeSegments accountSize(List<AccountSnapshot> accounts) {
        long[] counts = new long[accountSizeBandLimits.size() + 1];
        long unavailable = 0;
        for (AccountSnapshot account : accounts) {
            BigDecimal value = account.accountValue();
            if (value == null) {
                unavailable++;
                continue;
            }
            int band = 0;
            while (band < accountSizeBandLimits.size()
                    && value.compareTo(BigDecimal.valueOf(accountSizeBandLimits.get(band))) >= 0) {
                band++;
            }
            counts[band]++;
        }
        long measured = accounts.size() - unavailable;
        List<Segment> bands = new ArrayList<>();
        for (int band = 0; band < counts.length; band++) {
            bands.add(segment(bandLabel(band), counts[band], measured));
        }
        return new AccountSizeSegments(true, bands, unavailable);
    }

    private String bandLabel(int band) {
        if (band == 0) return "Under " + money(accountSizeBandLimits.get(0));
        if (band == accountSizeBandLimits.size()) {
            return money(accountSizeBandLimits.get(band - 1)) + "+";
        }
        return money(accountSizeBandLimits.get(band - 1)) + "–" + money(accountSizeBandLimits.get(band));
    }

    private static String money(long amount) {
        return amount >= 1000 && amount % 1000 == 0 ? "$" + amount / 1000 + "K" : "$" + amount;
    }

    private static List<Segment> engagement(List<AccountSnapshot> accounts, LocalDateTime now) {
        LocalDateTime cutoff = now.minusDays(ACTIVE_LOGIN_DAYS);
        long active = accounts.stream()
                .filter(account -> account.lastLoginAt() != null && !account.lastLoginAt().isBefore(cutoff))
                .count();
        long never = accounts.stream().filter(account -> account.lastLoginAt() == null).count();
        long total = accounts.size();
        return List.of(
                segment("Active (last " + ACTIVE_LOGIN_DAYS + " days)", active, total),
                segment("Inactive", total - active - never, total),
                segment("Never logged in", never, total));
    }

    private static List<Segment> tradingActivity(List<AccountSnapshot> accounts) {
        long[] counts = new long[4];
        for (AccountSnapshot account : accounts) {
            long orders = account.orders();
            counts[orders == 0 ? 0 : orders <= 2 ? 1 : orders <= 9 ? 2 : 3]++;
        }
        long total = accounts.size();
        return List.of(
                segment("No orders", counts[0], total),
                segment("1–2 orders", counts[1], total),
                segment("3–9 orders", counts[2], total),
                segment("10+ orders", counts[3], total));
    }

    private static Segment segment(String label, long count, long total) {
        return new Segment(label, count, total == 0 ? 0 : Math.round(count * 1000.0 / total) / 10.0);
    }

    public record ClientSegmentsResponse(
            LocalDate from,
            LocalDate toExclusive,
            long totalAccounts,
            long activeTraders,
            long totalOrders,
            double averageOrdersPerTrader,
            AccountSizeSegments accountSize,
            List<Segment> engagement,
            List<Segment> tradingActivity,
            List<DailyPoint> daily) {}

    public record AccountSizeSegments(boolean proposedBands, List<Segment> bands, long unavailable) {}

    public record Segment(String label, long count, double sharePercent) {}

    public record DailyPoint(LocalDate date, long orders, long activeTraders) {}
}
