package com.neueda.leap.insights;

import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import com.neueda.leap.insights.PortfolioSnapshot.Series;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Hand-built portfolios shared by the insight tests. */
public final class TestPortfolios {
    private TestPortfolios() {}

    public static Holding holding(String symbol, double qty, double cost, double price, Double daily, String sector) {
        return new Holding(symbol, qty, cost, price, daily, sector);
    }

    public static Series series(double... values) {
        List<String> dates = new ArrayList<>();
        LocalDate d = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < values.length; i++) dates.add(d.plusDays(i).toString());
        return new Series(dates, values);
    }

    public static PortfolioSnapshot snapshot(double cash, List<Holding> holdings, Map<String, Series> histories) {
        return new PortfolioSnapshot(Instant.parse("2026-06-01T12:00:00Z"), cash, holdings, histories, "SPY",
                Series.empty(), new double[0], 0, null, Map.of(), null);
    }

    public static InsightProperties props() {
        InsightProperties p = new InsightProperties();
        p.setMinObservations(3);
        return p;
    }
}
