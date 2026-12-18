package com.neueda.leap.insights;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** One persisted insight. Identity is (userId, ruleKey): a recurring condition updates the same row. */
@Entity
@Table(name = "insights")
public class Insight {

    public static final String ACTIVE = "ACTIVE";
    public static final String DISMISSED = "DISMISSED";
    public static final String RESOLVED = "RESOLVED";
    public static final String EXPIRED = "EXPIRED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(name = "rule_key", nullable = false)
    private String ruleKey;
    @Column(nullable = false)
    private String category;
    @Column(nullable = false)
    private String severity;
    @Column(nullable = false)
    private String source;
    @Column(nullable = false)
    private String title;
    @Column(nullable = false)
    private String message;
    private String recommendation;
    @Column(name = "metric_value")
    private Double metricValue;
    @Column(name = "threshold_value")
    private Double thresholdValue;
    @Column(nullable = false)
    private String evidence;
    @Column(nullable = false)
    private String status;
    @Column(name = "is_read", nullable = false)
    private boolean read;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected Insight() {}

    public Insight(Long userId, InsightResult r, Instant now, Instant expiresAt) {
        this.userId = userId;
        this.ruleKey = r.ruleKey();
        this.createdAt = now;
        this.status = ACTIVE;
        apply(r, now, expiresAt);
        this.read = false;
    }

    /** Copies the rule output onto this row (used for both new and refreshed insights). */
    public void apply(InsightResult r, Instant now, Instant expiresAt) {
        this.category = r.category();
        this.severity = r.severity();
        this.source = r.source();
        this.title = r.title();
        this.message = r.message();
        this.recommendation = r.recommendation();
        this.metricValue = r.metric();
        this.thresholdValue = r.threshold();
        this.evidence = r.evidenceJson();
        this.updatedAt = now;
        this.expiresAt = expiresAt;
        this.resolvedAt = null;
    }

    /** A material change makes the insight visible and unread again, even when it was dismissed or resolved. */
    public void reopen() {
        status = ACTIVE;
        read = false;
        resolvedAt = null;
    }

    public void resolve(Instant now) {
        status = RESOLVED;
        resolvedAt = now;
        updatedAt = now;
    }

    public void expire(Instant now) {
        status = EXPIRED;
        updatedAt = now;
    }

    public void markRead() { read = true; }

    public void dismiss(Instant now) {
        status = DISMISSED;
        read = true;
        updatedAt = now;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getRuleKey() { return ruleKey; }
    public String getCategory() { return category; }
    public String getSeverity() { return severity; }
    public String getSource() { return source; }
    public String getTitle() { return title; }
    public String getMessage() { return message; }
    public String getRecommendation() { return recommendation; }
    public Double getMetricValue() { return metricValue; }
    public Double getThresholdValue() { return thresholdValue; }
    public String getEvidence() { return evidence; }
    public String getStatus() { return status; }
    public boolean isRead() { return read; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getResolvedAt() { return resolvedAt; }
}
