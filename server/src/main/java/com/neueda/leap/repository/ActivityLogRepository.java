package com.neueda.leap.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ActivityLogRepository {

    private final JdbcTemplate jdbcTemplate;

    public ActivityLogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Every order outcome, newest first, keyset-paged on the primary key so deep pages stay cheap. */
    public List<LogRow> findNewest(Long beforeId, int limit) {
        return jdbcTemplate.query("""
                SELECT o.id, u.username, o.side, o.symbol, o.quantity, o.status, o.order_type,
                       o.limit_price, o.unit_price, o.total_value,
                       (o.quoted_price IS NOT NULL) AS placed_while_closed,
                       o.rejection_reason,
                       coalesce(o.executed_at, o.status_changed_at, o.submitted_at) AS happened_at
                FROM order_history o
                JOIN users u ON u.id = o.user_id
                WHERE (?::bigint IS NULL OR o.id < ?)
                ORDER BY o.id DESC
                LIMIT ?
                """,
                (resultSet, rowNumber) -> new LogRow(
                        resultSet.getLong("id"),
                        resultSet.getString("username"),
                        resultSet.getString("side"),
                        resultSet.getString("symbol"),
                        resultSet.getBigDecimal("quantity"),
                        resultSet.getString("status"),
                        resultSet.getString("order_type"),
                        resultSet.getBigDecimal("limit_price"),
                        resultSet.getBigDecimal("unit_price"),
                        resultSet.getBigDecimal("total_value"),
                        resultSet.getBoolean("placed_while_closed"),
                        resultSet.getString("rejection_reason"),
                        resultSet.getTimestamp("happened_at").toLocalDateTime()),
                beforeId, beforeId, limit);
    }

    /** Price fields are null until an order executes; {@code placedWhileClosed} marks queued orders. */
    public record LogRow(
            long id, String username, String side, String symbol, BigDecimal quantity,
            String status, String orderType, BigDecimal limitPrice, BigDecimal unitPrice,
            BigDecimal totalValue, boolean placedWhileClosed, String rejectionReason,
            LocalDateTime happenedAt) {}
}
