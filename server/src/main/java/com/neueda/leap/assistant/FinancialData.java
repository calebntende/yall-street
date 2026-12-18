package com.neueda.leap.assistant;

import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.CompanyRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.service.MarketDataProvider;
import com.neueda.leap.service.MarketDataProvider.Point;
import com.neueda.leap.service.MarketHoursService;
import com.neueda.leap.service.MarketIndicesService;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Read-only financial data and metrics for the assistant, scoped to the user passed in by the server. All arithmetic is Java. */
@Component
public class FinancialData {

    public record Chart(String type, String title, String yLabel, List<String> labels, List<Line> series) {
        public record Line(String name, List<Double> values) {}
    }

    /** Computed facts plus the source label and timestamp shown to the user; {@code chart} is optional. */
    public record Result(Object data, String source, String asOf, Chart chart) {
        public static Result error(String message) {
            return new Result(Map.of("error", message), null, null, null);
        }
    }

    static final Set<String> RANGES = Set.of("1W", "1M", "3M", "1Y", "5Y");
    private static final int MAX_CHART_POINTS = 60;
    private static final int MAX_MODEL_POINTS = 24;

    private final AccountBalanceRepository balances;
    private final PortfolioPositionRepository positions;
    private final MarketQuoteRepository quotes;
    private final CompanyRepository companies;
    private final MarketDataProvider provider;
    private final MarketIndicesService indices;
    private final Clock clock;

    public FinancialData(AccountBalanceRepository balances,
            PortfolioPositionRepository positions, MarketQuoteRepository quotes, CompanyRepository companies,
            MarketDataProvider provider, MarketIndicesService indices, Clock clock) {
        this.balances = balances;
        this.positions = positions;
        this.quotes = quotes;
        this.companies = companies;
        this.provider = provider;
        this.indices = indices;
        this.clock = clock;
    }

    // ---- tools ----

    public Result portfolio(User user, boolean analysis) {
        BigDecimal cash = balances.findById(user.getId()).map(b -> b.getCashBalance()).orElse(BigDecimal.ZERO);
        List<PortfolioPosition> held = positions.findAllByUserId(user.getId());
        Map<String, MarketQuote> bySymbol = new LinkedHashMap<>();
        quotes.findAllBySymbolIn(held.stream().map(PortfolioPosition::getSymbol).toList())
                .forEach(q -> bySymbol.put(q.getSymbol(), q));

        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> unpriced = new ArrayList<>();
        double equity = 0, cost = 0, dailyPnl = 0;
        for (PortfolioPosition p : held) {
            MarketQuote q = bySymbol.get(p.getSymbol());
            if (q == null) { unpriced.add(p.getSymbol()); continue; }
            double value = p.getQuantity().multiply(q.getCurrentPrice()).doubleValue();
            double basis = p.getQuantity().multiply(p.getAveragePrice()).doubleValue();
            double prevValue = p.getQuantity().multiply(q.getSessionOpenPrice()).doubleValue();
            equity += value; cost += basis; dailyPnl += value - prevValue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", p.getSymbol());
            row.put("quantity", p.getQuantity());
            row.put("price", q.getCurrentPrice());
            row.put("marketValue", r2(value));
            row.put("gainLossVsCost", r2(value - basis));
            row.put("gainLossPercent", pct(value - basis, basis));
            row.put("dailyChangePercent", q.getDailyChangePercent());
            rows.add(row);
        }
        double total = equity + cash.doubleValue();
        for (Map<String, Object> row : rows) row.put("weightPercent", pct(((Number) row.get("marketValue")).doubleValue(), total));
        rows.sort((a, b) -> Double.compare(((Number) b.get("marketValue")).doubleValue(), ((Number) a.get("marketValue")).doubleValue()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cash", cash);
        out.put("equityValue", r2(equity));
        out.put("totalValue", r2(total));
        out.put("dailyChange", r2(dailyPnl));
        out.put("dailyChangePercent", pct(dailyPnl, total - dailyPnl));
        out.put("positionCount", held.size());
        out.put("positions", rows);
        if (!unpriced.isEmpty()) out.put("positionsWithoutPrice", unpriced);
        if (analysis) {
            double hhi = 0;
            for (Map<String, Object> row : rows) {
                double w = ((Number) row.get("weightPercent")).doubleValue() / 100;
                hhi += w * w;
            }
            out.put("cashPercent", pct(cash.doubleValue(), total));
            out.put("largestPositionPercent", rows.isEmpty() ? 0 : rows.get(0).get("weightPercent"));
            out.put("concentrationIndex", r2(hhi));
            out.put("totalGainLossVsCost", r2(equity - cost));
            out.put("totalGainLossPercent", pct(equity - cost, cost));
        }
        return new Result(out, analysis ? "Portfolio analysis (computed)" : "Account portfolio", now(), null);
    }

    public Result marketIndices() {
        var snapshot = indices.snapshot();
        return new Result(snapshot, "Market indices (ETF proxies)", snapshot.updatedAt() == null ? now() : snapshot.updatedAt(), null);
    }

    public Result stockQuote(String symbol) {
        Optional<MarketQuote> found = quotes.findById(symbol);
        if (found.isEmpty()) return Result.error("No quote data is available for " + symbol + ".");
        MarketQuote q = found.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbol", symbol);
        out.put("name", companies.findById(symbol).map(c -> c.getName()).orElse(symbol));
        out.put("price", q.getCurrentPrice());
        out.put("previousClose", q.getSessionOpenPrice());
        out.put("dailyChangePercent", q.getDailyChangePercent());
        out.put("simulated", !MarketQuote.SOURCE_REAL.equals(q.getSource()));
        String asOf = q.getPriceAsOf().atZone(MarketHoursService.MARKET_ZONE).toInstant().toString();
        return new Result(out, "Quote " + symbol, asOf, null);
    }

    public Result history(String symbol, String range) {
        List<Point> points = series(symbol, range);
        if (points == null) return Result.error("No price history is available for " + symbol + " over " + range + ".");
        Stats s = stats(points);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbol", symbol);
        out.put("range", range);
        out.put("startPrice", points.get(0).value());
        out.put("endPrice", points.get(points.size() - 1).value());
        out.put("returnPercent", s.totalReturn);
        out.put("high", s.high);
        out.put("low", s.low);
        out.put("maxDrawdownPercent", s.maxDrawdown);
        out.put("samples", sample(points, MAX_MODEL_POINTS));
        List<Point> shown = sample(points, MAX_CHART_POINTS);
        Chart chart = new Chart("line", symbol + " price, " + range, "USD", shown.stream().map(p -> date(p)).toList(),
                List.of(new Chart.Line(symbol, shown.stream().map(p -> r2(p.value().doubleValue())).toList())));
        return new Result(out, "History " + symbol + " " + range, now(), chart);
    }

    public Result compare(List<String> symbols, String range) {
        Map<String, Map<String, Double>> byDate = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String symbol : symbols) {
            List<Point> points = series(symbol, range);
            if (points == null) { missing.add(symbol); continue; }
            Stats s = stats(points);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", symbol);
            row.put("returnPercent", s.totalReturn);
            row.put("volatilityPercent", s.volatility);
            row.put("maxDrawdownPercent", s.maxDrawdown);
            rows.add(row);
            Map<String, Double> normalized = new LinkedHashMap<>();
            double base = points.get(0).value().doubleValue();
            for (Point p : points) normalized.put(date(p), r2(p.value().doubleValue() / base * 100));
            byDate.put(symbol, normalized);
        }
        if (rows.size() < 2) return Result.error("Not enough price history to compare: " + String.join(", ", missing) + " unavailable.");
        // Chart only the dates every compared symbol has, so lines line up point for point.
        Set<String> common = new LinkedHashSet<>(byDate.values().iterator().next().keySet());
        byDate.values().forEach(m -> common.retainAll(m.keySet()));
        List<String> labels = sampleStrings(new ArrayList<>(common), MAX_CHART_POINTS);
        List<Chart.Line> lines = byDate.entrySet().stream()
                .map(e -> new Chart.Line(e.getKey(), labels.stream().map(e.getValue()::get).toList())).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("range", range);
        out.put("comparison", rows);
        if (!missing.isEmpty()) out.put("unavailable", missing);
        Chart chart = labels.size() < 2 ? null : new Chart("line", "Growth of 100, " + range, "Indexed to 100", labels, lines);
        return new Result(out, "Comparison " + String.join(", ", byDate.keySet()) + " " + range, now(), chart);
    }

    // ---- helpers ----

    private record Stats(double totalReturn, double volatility, double maxDrawdown, BigDecimal high, BigDecimal low) {}

    private Stats stats(List<Point> points) {
        double first = points.get(0).value().doubleValue();
        double last = points.get(points.size() - 1).value().doubleValue();
        double peak = first, drawdown = 0, sum = 0, sumSq = 0;
        BigDecimal high = points.get(0).value(), low = high;
        for (int i = 0; i < points.size(); i++) {
            double v = points.get(i).value().doubleValue();
            peak = Math.max(peak, v);
            drawdown = Math.min(drawdown, (v - peak) / peak * 100);
            if (points.get(i).value().compareTo(high) > 0) high = points.get(i).value();
            if (points.get(i).value().compareTo(low) < 0) low = points.get(i).value();
            if (i > 0) {
                double r = v / points.get(i - 1).value().doubleValue() - 1;
                sum += r; sumSq += r * r;
            }
        }
        int n = Math.max(1, points.size() - 1);
        double variance = Math.max(0, sumSq / n - (sum / n) * (sum / n));
        return new Stats(pct(last - first, first), r2(Math.sqrt(variance) * 100), r2(drawdown), high, low);
    }

    /** Oldest-first points, or null when the symbol is untracked or has fewer than two usable points. */
    private List<Point> series(String symbol, String range) {
        if (quotes.findById(symbol).isEmpty()) return null;
        return provider.history(symbol, range)
                .map(list -> list.stream().filter(p -> p.value() != null && p.value().signum() > 0).toList())
                .filter(list -> list.size() >= 2).orElse(null);
    }

    private static List<Point> sample(List<Point> points, int max) {
        if (points.size() <= max) return points;
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < max; i++) out.add(points.get((int) Math.round((double) i * (points.size() - 1) / (max - 1))));
        return out;
    }

    private static List<String> sampleStrings(List<String> items, int max) {
        if (items.size() <= max) return items;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < max; i++) out.add(items.get((int) Math.round((double) i * (items.size() - 1) / (max - 1))));
        return out;
    }

    private static String date(Point p) {
        return p.timestamp().length() >= 10 ? p.timestamp().substring(0, 10) : p.timestamp();
    }

    private String now() {
        return clock.instant().toString();
    }

    private static double r2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double pct(double part, double whole) {
        return whole == 0 ? 0 : r2(part / whole * 100);
    }
}
