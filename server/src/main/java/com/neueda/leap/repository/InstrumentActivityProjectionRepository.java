package com.neueda.leap.repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class InstrumentActivityProjectionRepository {

    private static final String PROJECTION_NAME = "instrument-activity";
    private final JdbcTemplate jdbcTemplate;

    public InstrumentActivityProjectionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long lockLastProjectedTradeId() {
        Long lastTradeId = jdbcTemplate.queryForObject(
                "SELECT last_trade_id FROM analyst_projection_checkpoint "
                        + "WHERE projection_name = ? FOR UPDATE",
                Long.class,
                PROJECTION_NAME);
        if (lastTradeId == null) {
            throw new IllegalStateException("Instrument activity projection checkpoint is missing.");
        }
        return lastTradeId;
    }

    public void addExecution(LocalDate activityDate, String symbol, boolean sell) {
        int buy = sell ? 0 : 1;
        int sold = sell ? 1 : 0;
        jdbcTemplate.update("""
                INSERT INTO analyst_daily_instrument_activity
                    (activity_date, symbol, execution_count, buy_count, sell_count)
                VALUES (?, ?, 1, ?, ?)
                ON CONFLICT (activity_date, symbol)
                DO UPDATE SET
                    execution_count = analyst_daily_instrument_activity.execution_count + 1,
                    buy_count = analyst_daily_instrument_activity.buy_count + EXCLUDED.buy_count,
                    sell_count = analyst_daily_instrument_activity.sell_count + EXCLUDED.sell_count
                """, Date.valueOf(activityDate), symbol, buy, sold);
    }

    public void advanceCheckpoint(long lastTradeId) {
        int updated = jdbcTemplate.update("""
                UPDATE analyst_projection_checkpoint
                SET last_trade_id = ?, updated_at = CURRENT_TIMESTAMP
                WHERE projection_name = ?
                """, lastTradeId, PROJECTION_NAME);
        if (updated != 1) {
            throw new IllegalStateException("Instrument activity projection checkpoint could not be updated.");
        }
    }

    public List<DailyInstrumentActivity> findTopSymbolsBetween(LocalDate from, LocalDate toExclusive) {
        return jdbcTemplate.query("""
                WITH top_symbols AS (
                    SELECT symbol
                    FROM analyst_daily_instrument_activity
                    WHERE activity_date >= ? AND activity_date < ?
                    GROUP BY symbol
                    ORDER BY SUM(execution_count) DESC, symbol
                    LIMIT 5
                )
                SELECT activity_date, symbol, execution_count
                FROM analyst_daily_instrument_activity
                WHERE activity_date >= ? AND activity_date < ?
                  AND symbol IN (SELECT symbol FROM top_symbols)
                ORDER BY symbol, activity_date
                """,
                (resultSet, rowNumber) -> new DailyInstrumentActivity(
                        resultSet.getDate("activity_date").toLocalDate(),
                        resultSet.getString("symbol"),
                        resultSet.getLong("execution_count")),
                Date.valueOf(from),
                Date.valueOf(toExclusive),
                Date.valueOf(from),
                Date.valueOf(toExclusive));
    }

    public List<SymbolTotal> findTotalsBetween(LocalDate from, LocalDate toExclusive) {
        return jdbcTemplate.query("""
                SELECT symbol,
                       SUM(execution_count) AS execution_count,
                       SUM(buy_count) AS buy_count,
                       SUM(sell_count) AS sell_count
                FROM analyst_daily_instrument_activity
                WHERE activity_date >= ? AND activity_date < ?
                GROUP BY symbol
                ORDER BY SUM(execution_count) DESC, symbol
                """,
                (resultSet, rowNumber) -> new SymbolTotal(
                        resultSet.getString("symbol"),
                        resultSet.getLong("execution_count"),
                        resultSet.getLong("buy_count"),
                        resultSet.getLong("sell_count")),
                Date.valueOf(from),
                Date.valueOf(toExclusive));
    }

    /** Per-symbol totals tagged with a normalised asset class (asset_type casing is inconsistent). */
    public List<ClassSymbolTotal> findClassSymbolTotalsBetween(LocalDate from, LocalDate toExclusive) {
        return jdbcTemplate.query("""
                SELECT CASE
                           WHEN c.asset_type IS NULL OR TRIM(c.asset_type) = '' THEN 'Unclassified'
                           WHEN UPPER(c.asset_type) = 'ETF' THEN 'ETF'
                           ELSE INITCAP(TRIM(c.asset_type))
                       END AS asset_class,
                       a.symbol,
                       SUM(a.execution_count) AS execution_count,
                       SUM(a.buy_count) AS buy_count,
                       SUM(a.sell_count) AS sell_count
                FROM analyst_daily_instrument_activity a
                LEFT JOIN companies c ON c.symbol = a.symbol
                WHERE a.activity_date >= ? AND a.activity_date < ?
                GROUP BY asset_class, a.symbol
                ORDER BY SUM(a.execution_count) DESC, a.symbol
                """,
                (resultSet, rowNumber) -> new ClassSymbolTotal(
                        resultSet.getString("asset_class"),
                        resultSet.getString("symbol"),
                        resultSet.getLong("execution_count"),
                        resultSet.getLong("buy_count"),
                        resultSet.getLong("sell_count")),
                Date.valueOf(from),
                Date.valueOf(toExclusive));
    }

    public record ClassSymbolTotal(
            String assetClass, String symbol, long executionCount, long buyCount, long sellCount) {}

    public record SymbolTotal(String symbol, long executionCount, long buyCount, long sellCount) {}

    public record DailyInstrumentActivity(LocalDate date, String symbol, long executionCount) {}
}
