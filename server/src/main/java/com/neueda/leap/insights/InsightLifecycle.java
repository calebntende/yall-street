package com.neueda.leap.insights;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Keeps persisted insights in step with the latest evaluation. Identity is (user, ruleKey):
 * <ul>
 * <li>new condition: create ACTIVE and unread;</li>
 * <li>condition still true: refresh the row and extend expiry; a material change (severity change or metric moved by
 *     more than the configured fraction) makes it unread again and re-opens a dismissed one;</li>
 * <li>condition gone: RESOLVED; a returning condition re-opens the same row;</li>
 * <li>rules that could not be evaluated leave their insights untouched, except that ACTIVE ones past expiry become EXPIRED.</li>
 * </ul>
 */
@Component
public class InsightLifecycle {

    /** Counts of what changed in one reconciliation. */
    public record Outcome(int created, int reopened, int updated, int resolved, int expired) {
        public int newlyVisible() {
            return created + reopened;
        }
    }

    private final InsightRepository repository;
    private final InsightProperties props;

    public InsightLifecycle(InsightRepository repository, InsightProperties props) {
        this.repository = repository;
        this.props = props;
    }

    /**
     * @param evaluated rule ids that were evaluated successfully (their absent insights are resolved)
     * @param triggered everything that is true now
     */
    public Outcome reconcile(long userId, Set<String> evaluated, List<InsightResult> triggered, Instant now) {
        Map<String, Insight> existing = new HashMap<>();
        repository.findAllByUserId(userId).forEach(i -> existing.put(i.getRuleKey(), i));
        Instant expiry = now.plus(Duration.ofHours(props.getExpiryHours()));
        int created = 0, reopened = 0, updated = 0, resolved = 0, expired = 0;

        Set<String> triggeredKeys = new java.util.HashSet<>();
        for (InsightResult r : triggered) {
            triggeredKeys.add(r.ruleKey());
            Insight row = existing.get(r.ruleKey());
            if (row == null) {
                repository.save(new Insight(userId, r, now, expiry));
                created++;
                continue;
            }
            boolean material = isMaterial(row, r);
            switch (row.getStatus()) {
                case Insight.ACTIVE -> {
                    row.apply(r, now, expiry);
                    if (material) {
                        row.reopen();
                        reopened++;
                    } else {
                        updated++;
                    }
                    repository.save(row);
                }
                case Insight.DISMISSED -> {
                    if (material) {
                        row.apply(r, now, expiry);
                        row.reopen();
                        repository.save(row);
                        reopened++;
                    }
                }
                default -> {
                    row.apply(r, now, expiry);
                    row.reopen();
                    repository.save(row);
                    reopened++;
                }
            }
        }

        for (Insight row : existing.values()) {
            if (triggeredKeys.contains(row.getRuleKey())) continue;
            boolean open = Insight.ACTIVE.equals(row.getStatus()) || Insight.DISMISSED.equals(row.getStatus());
            if (!open) continue;
            if (evaluated.contains(ruleIdOf(row.getRuleKey()))) {
                row.resolve(now);
                repository.save(row);
                resolved++;
            } else if (Insight.ACTIVE.equals(row.getStatus()) && row.getExpiresAt().isBefore(now)) {
                row.expire(now);
                repository.save(row);
                expired++;
            }
        }
        return new Outcome(created, reopened, updated, resolved, expired);
    }

    boolean isMaterial(Insight row, InsightResult r) {
        if (!row.getSeverity().equals(r.severity())) return true;
        Double old = row.getMetricValue();
        Double now = r.metric();
        if (old == null || now == null) return (old == null) != (now == null);
        double base = Math.max(Math.abs(old), 1e-9);
        return Math.abs(now - old) / base > props.getMaterialChange();
    }

    static String ruleIdOf(String ruleKey) {
        int i = ruleKey.indexOf(':');
        return i < 0 ? ruleKey : ruleKey.substring(0, i);
    }
}
