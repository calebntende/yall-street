package com.neueda.leap.repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ClientActivityProjectionRepository {

    private final JdbcTemplate jdbcTemplate;

    public ClientActivityProjectionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void addExecution(LocalDate activityDate, long userId, boolean sell) {
        jdbcTemplate.update("""
                INSERT INTO analyst_daily_client_activity
                    (activity_date, user_id, execution_count, buy_count, sell_count)
                VALUES (?, ?, 1, ?, ?)
                ON CONFLICT (activity_date, user_id)
                DO UPDATE SET
                    execution_count = analyst_daily_client_activity.execution_count + 1,
                    buy_count = analyst_daily_client_activity.buy_count + EXCLUDED.buy_count,
                    sell_count = analyst_daily_client_activity.sell_count + EXCLUDED.sell_count
                """, Date.valueOf(activityDate), userId, sell ? 0 : 1, sell ? 1 : 0);
    }

    /** One row per account holder; reads the projection and account tables, never trade_history. */
    public List<AccountSnapshot> findAccountSnapshots(
            LocalDate from, LocalDate toExclusive, LocalDateTime valueCutoff) {
        return jdbcTemplate.query("""
                SELECT a.user_id,
                       u.last_login_at,
                       (SELECT h.total_account_value
                        FROM account_value_history h
                        WHERE h.user_id = a.user_id AND h.recorded_at < ?
                        ORDER BY h.recorded_at DESC
                        LIMIT 1) AS account_value,
                       COALESCE((SELECT SUM(c.execution_count)
                                 FROM analyst_daily_client_activity c
                                 WHERE c.user_id = a.user_id
                                   AND c.activity_date >= ? AND c.activity_date < ?), 0) AS orders
                FROM accounts a
                JOIN users u ON u.id = a.user_id
                """,
                (resultSet, rowNumber) -> {
                    Timestamp lastLogin = resultSet.getTimestamp("last_login_at");
                    return new AccountSnapshot(
                            resultSet.getLong("user_id"),
                            lastLogin == null ? null : lastLogin.toLocalDateTime(),
                            resultSet.getBigDecimal("account_value"),
                            resultSet.getLong("orders"));
                },
                Timestamp.valueOf(valueCutoff),
                Date.valueOf(from),
                Date.valueOf(toExclusive));
    }

    public List<DailyClientActivity> findDailyBetween(LocalDate from, LocalDate toExclusive) {
        return jdbcTemplate.query("""
                SELECT activity_date,
                       SUM(execution_count) AS orders,
                       COUNT(*) AS active_traders
                FROM analyst_daily_client_activity
                WHERE activity_date >= ? AND activity_date < ?
                GROUP BY activity_date
                ORDER BY activity_date
                """,
                (resultSet, rowNumber) -> new DailyClientActivity(
                        resultSet.getDate("activity_date").toLocalDate(),
                        resultSet.getLong("orders"),
                        resultSet.getLong("active_traders")),
                Date.valueOf(from),
                Date.valueOf(toExclusive));
    }

    public record AccountSnapshot(
            long userId, LocalDateTime lastLoginAt, BigDecimal accountValue, long orders) {}

    public record DailyClientActivity(LocalDate date, long orders, long activeTraders) {}
}
