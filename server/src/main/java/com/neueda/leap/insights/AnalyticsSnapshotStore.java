package com.neueda.leap.insights;

import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Latest analytics result per user. Writes only move forward in source-event time so stale events cannot win. */
@Repository
public class AnalyticsSnapshotStore {

    public record Stored(String payload, Double hhi, Instant sourceEventAt, Instant computedAt) {}

    private final JdbcTemplate jdbc;

    public AnalyticsSnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Stored> find(long userId) {
        return jdbc.query("SELECT payload, hhi, source_event_at, computed_at FROM portfolio_analytics_snapshots WHERE user_id = ?",
                (rs, i) -> new Stored(rs.getString(1), (Double) rs.getObject(2),
                        rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant()), userId)
                .stream().findFirst();
    }

    /** Returns false when a newer source event is already stored. */
    public boolean saveIfNewer(long userId, String payload, Double hhi, Instant sourceEventAt, Instant computedAt) {
        return jdbc.update("""
                INSERT INTO portfolio_analytics_snapshots (user_id, payload, hhi, source_event_at, computed_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET payload = EXCLUDED.payload, hhi = EXCLUDED.hhi,
                    source_event_at = EXCLUDED.source_event_at, computed_at = EXCLUDED.computed_at
                WHERE portfolio_analytics_snapshots.source_event_at <= EXCLUDED.source_event_at
                """, userId, payload, hhi, java.sql.Timestamp.from(sourceEventAt),
                java.sql.Timestamp.from(computedAt)) == 1;
    }
}
