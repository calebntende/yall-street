package com.neueda.leap.fauxnance;

import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcUsageStore implements UsageStore {

    private final JdbcTemplate jdbc;

    public JdbcUsageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int calls(LocalDate day) {
        return jdbc.query("SELECT calls FROM fauxnance_api_usage WHERE usage_date = ?",
                rows -> rows.next() ? rows.getInt(1) : 0, day);
    }

    @Override
    public boolean tryIncrement(LocalDate day, int cap) {
        if (cap <= 0) return false;
        // A single statement, so concurrent instances serialise on the row lock and can never pass the cap.
        return !jdbc.queryForList(
                "INSERT INTO fauxnance_api_usage (usage_date, calls) VALUES (?, 1) "
                        + "ON CONFLICT (usage_date) DO UPDATE SET calls = fauxnance_api_usage.calls + 1 "
                        + "WHERE fauxnance_api_usage.calls < ? RETURNING calls",
                Integer.class, day, cap).isEmpty();
    }

    @Override
    public void raiseTo(LocalDate day, int calls) {
        jdbc.update("INSERT INTO fauxnance_api_usage (usage_date, calls) VALUES (?, ?) "
                + "ON CONFLICT (usage_date) DO UPDATE SET calls = GREATEST(fauxnance_api_usage.calls, EXCLUDED.calls)",
                day, calls);
    }
}
