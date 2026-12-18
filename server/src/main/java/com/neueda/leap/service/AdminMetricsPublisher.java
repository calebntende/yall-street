package com.neueda.leap.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Broadcasts authoritative admin metric snapshots to {@code /topic/admin/metrics}. Snapshots are always recomputed
 * from the database; they are sent after the triggering transaction commits and only when a value actually changed.
 * A short scheduled check covers changes without an explicit trigger (new users, account status, alert aging, the
 * daily reset), so Kafka is not required.
 */
@Component
public class AdminMetricsPublisher {

    public static final String DESTINATION = "/topic/admin/metrics";

    /** Published inside a business transaction; handled only if that transaction commits. */
    public record MetricsChanged() {}

    public record Snapshot(
            long version,
            Instant generatedAt,
            long activeUsers,
            long activeUsersYesterday,
            long ordersToday,
            long ordersYesterday,
            BigDecimal tradingVolumeToday,
            BigDecimal tradingVolumeYesterday,
            long openAlerts) {}

    private final AdminService adminService;
    private final SimpMessagingTemplate messaging;
    private Snapshot last;
    private long version;

    public AdminMetricsPublisher(AdminService adminService, SimpMessagingTemplate messaging) {
        this.adminService = adminService;
        this.messaging = messaging;
    }

    public synchronized Snapshot current() {
        return refresh(false);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderExecuted(OrderService.OrderExecutedEvent event) {
        publish();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMetricsChanged(MetricsChanged event) {
        publish();
    }

    @Scheduled(fixedDelayString = "${app.admin.metrics-check-ms:3000}", initialDelay = 5000)
    public void publishIfChanged() {
        publish();
    }

    private synchronized void publish() {
        try {
            refresh(true);
        } catch (RuntimeException ignored) {
            // The next trigger or scheduled check retries; clients also fall back to polling.
        }
    }

    private Snapshot refresh(boolean broadcast) {
        AdminService.DashboardMetrics m = adminService.getDashboardMetrics();
        long alerts = adminService.getAlerts().size();
        if (last != null && sameValues(last, m, alerts)) return last;
        Snapshot next = new Snapshot(++version, Instant.now(), m.activeUsers(), m.activeUsersYesterday(),
                m.ordersToday(), m.ordersYesterday(), m.tradingVolumeToday(), m.tradingVolumeYesterday(), alerts);
        last = next;
        if (broadcast) messaging.convertAndSend(DESTINATION, next);
        return next;
    }

    private static boolean sameValues(Snapshot s, AdminService.DashboardMetrics m, long alerts) {
        return s.activeUsers() == m.activeUsers() && s.activeUsersYesterday() == m.activeUsersYesterday()
                && s.ordersToday() == m.ordersToday() && s.ordersYesterday() == m.ordersYesterday()
                && s.openAlerts() == alerts
                && Objects.compare(s.tradingVolumeToday(), m.tradingVolumeToday(), BigDecimal::compareTo) == 0
                && Objects.compare(s.tradingVolumeYesterday(), m.tradingVolumeYesterday(), BigDecimal::compareTo) == 0;
    }
}
