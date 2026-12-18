package com.neueda.leap.insights;

import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.OrderService.OrderExecutedEvent;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Kafka-off fallback: refreshes insights after the order commits, off the request thread. Failures are logged and
 * never reach the order flow.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "false", matchIfMissing = true)
public class LocalInsightTrigger {

    private static final Logger log = LoggerFactory.getLogger(LocalInsightTrigger.class);

    private final InsightService insights;
    private final UserRepository users;
    private final TransactionTemplate tx;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "insight-refresh");
        t.setDaemon(true);
        return t;
    });

    public LocalInsightTrigger(InsightService insights, UserRepository users, PlatformTransactionManager txManager) {
        this.insights = insights;
        this.users = users;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onExecuted(OrderExecutedEvent event) {
        if ("PENDING".equals(event.result().status())) return;
        Instant eventAt = Instant.now();
        executor.execute(() -> {
            try {
                users.findByUsername(event.username()).ifPresent(u ->
                        tx.executeWithoutResult(s -> insights.refresh(u.getId(), eventAt, "LOCAL_ORDER")));
            } catch (RuntimeException e) {
                log.warn("Insight refresh failed for {}: {}", event.username(), e.toString());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
