package com.neueda.leap.insights;

import com.neueda.leap.insights.PortfolioAnalytics.CorrelationMatrix;
import com.neueda.leap.insights.PortfolioAnalytics.DataQuality;
import com.neueda.leap.insights.PortfolioAnalytics.Factor;
import com.neueda.leap.insights.PortfolioAnalytics.HoldingView;
import com.neueda.leap.insights.PortfolioAnalytics.Performance;
import com.neueda.leap.insights.PortfolioAnalytics.Scores;
import com.neueda.leap.insights.PortfolioAnalytics.SectorView;
import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import com.neueda.leap.insights.PortfolioSnapshot.Series;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * Turns a {@link PortfolioSnapshot} into allocation, risk and diversification metrics and the educational scores.
 *
 * <p>Scoring formulas (all weights renormalised over the components that are available; scores are educational
 * application metrics, not validated financial risk ratings):
 * <ul>
 * <li>Diversification (0-100) = 35% holding spread + 25% sector spread + 25% correlation + 15% holding count, where
 *     spread = clamp((1 - HHI) / 0.8), correlation = 1 - clamp(average pairwise correlation), count = min(n, 8) / 8.</li>
 * <li>Risk (0-100) = 30% volatility (/40%) + 20% drawdown (/30%) + 20% top holding ((w-10%)/60%) + 10% top sector
 *     ((w-25%)/65%) + 10% correlation + 10% negative recent return (/15%), then scaled by (1 - cash share / 2).
 *     Bands: below 25 LOW, below 50 MODERATE, below 75 HIGH, otherwise VERY_HIGH.</li>
 * <li>Health (0-100) = 45% diversification + 40% (100 - risk) + 15% cash balance (best between 2% and 30% cash).</li>
 * </ul>
 */
@Component
public class PortfolioAnalyticsCalculator {

    public static final String UNCLASSIFIED = "Unclassified";
    public static final String FUND_SECTOR = "Diversified ETF";
    static final String FORMULA = "Health = 45% diversification + 40% (100 - risk) + 15% cash balance. "
            + "Educational metrics, not validated financial risk ratings.";
    private static final int LOOKBACK_DAYS = 252;

    private final InsightProperties props;

    public PortfolioAnalyticsCalculator(InsightProperties props) {
        this.props = props;
    }

    public PortfolioAnalytics compute(PortfolioSnapshot s) {
        double total = s.total();
        double invested = s.invested();
        Map<String, String> unavailable = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();

        if (s.holdings().isEmpty() || invested <= 0) {
            unavailable.put("allocation", "No invested holdings.");
            return emptyResult(s, total, unavailable);
        }

        List<Holding> sorted = s.holdings().stream()
                .sorted(Comparator.comparingDouble(Holding::value).reversed()).toList();
        double[] weights = sorted.stream().mapToDouble(h -> h.value() / invested).toArray();
        double cashWeight = total > 0 ? s.cash() / total : 0;

        Map<String, Double> sectorValues = new LinkedHashMap<>();
        for (Holding h : sorted) sectorValues.merge(sector(h), h.value(), Double::sum);
        List<SectorView> sectors = sectorValues.entrySet().stream()
                .map(e -> new SectorView(e.getKey(), e.getValue(), e.getValue() / invested))
                .sorted(Comparator.comparingDouble(SectorView::value).reversed()).toList();
        boolean sectorsKnown = sectors.stream().anyMatch(v -> !UNCLASSIFIED.equals(v.sector()));
        if (!sectorsKnown) unavailable.put("sectorAllocation", "Sector information is not available for these holdings.");
        double maxHolding = weights[0];
        // Funds are diversified by construction, so only single-company sectors count towards sector concentration.
        Double maxSector = !sectorsKnown ? null : sectors.stream()
                .filter(v -> !UNCLASSIFIED.equals(v.sector()) && !FUND_SECTOR.equals(v.sector()))
                .map(SectorView::weight).findFirst().orElse(0.0);
        Double hhi = PortfolioMath.hhi(weights).isPresent() ? PortfolioMath.hhi(weights).getAsDouble() : null;

        // Historical series for held symbols, aligned on common dates.
        Map<String, Map<String, Double>> byDate = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (Holding h : sorted) {
            Series series = s.histories().get(h.symbol());
            if (series == null || series.size() < props.getMinObservations() + 1) missing.add(h.symbol());
            else byDate.put(h.symbol(), toMap(series));
        }
        List<String> alignedDates = missing.isEmpty() ? commonDates(byDate, LOOKBACK_DAYS + 1) : List.of();
        int observations = Math.max(0, alignedDates.size() - 1);
        boolean historyOk = missing.isEmpty() && observations >= props.getMinObservations();
        double[][] assetReturns = new double[sorted.size()][];
        double[] portfolioReturns = new double[0];
        if (historyOk) {
            for (int i = 0; i < sorted.size(); i++) {
                assetReturns[i] = PortfolioMath.simpleReturns(prices(byDate.get(sorted.get(i).symbol()), alignedDates));
                if (assetReturns[i].length != observations) historyOk = false;
            }
        }
        if (historyOk) {
            portfolioReturns = new double[observations];
            for (int t = 0; t < observations; t++) {
                double r = 0;
                for (int i = 0; i < sorted.size(); i++) r += sorted.get(i).value() / total * assetReturns[i][t];
                portfolioReturns[t] = r;
            }
        } else {
            String reason = !missing.isEmpty()
                    ? "Price history is missing for " + String.join(", ", missing) + "."
                    : "Fewer than " + props.getMinObservations() + " aligned daily observations are available.";
            for (String metric : List.of("volatility", "maxDrawdown", "sharpeRatio", "correlation")) {
                unavailable.put(metric, reason);
            }
            notes.add(reason);
        }

        Double volatility = optional(historyOk ? PortfolioMath.annualizedVolatility(portfolioReturns,
                props.getTradingDaysPerYear(), props.getMinObservations()) : OptionalDouble.empty());
        Double drawdown = optional(historyOk ? PortfolioMath.maxDrawdown(portfolioReturns,
                props.getMinObservations()) : OptionalDouble.empty());
        Double sharpe = optional(historyOk ? PortfolioMath.sharpe(portfolioReturns, props.getRiskFreeRate(),
                props.getTradingDaysPerYear(), props.getMinObservations()) : OptionalDouble.empty());
        if (historyOk && volatility == null) unavailable.put("volatility", "Return series has no variance.");
        if (historyOk && sharpe == null) unavailable.put("sharpeRatio", "Return series has no variance.");

        CorrelationMatrix correlation = null;
        Double avgCorrelation = null;
        if (historyOk && sorted.size() >= 2) {
            int n = Math.min(sorted.size(), 10);
            Double[][] matrix = new Double[n][n];
            double sum = 0;
            int pairs = 0;
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (i == j) {
                        matrix[i][j] = 1.0;
                        continue;
                    }
                    OptionalDouble c = PortfolioMath.pearson(assetReturns[i], assetReturns[j]);
                    matrix[i][j] = c.isPresent() ? c.getAsDouble() : null;
                    if (c.isPresent() && i < j) {
                        sum += c.getAsDouble();
                        pairs++;
                    }
                }
            }
            correlation = new CorrelationMatrix(sorted.stream().limit(n).map(Holding::symbol).toList(), matrix);
            avgCorrelation = pairs == 0 ? null : sum / pairs;
            if (avgCorrelation == null) unavailable.put("correlation", "Holdings have no return variance.");
        } else if (historyOk) {
            unavailable.put("correlation", "At least two holdings are needed.");
        }

        // Returns: account-value time-weighted return versus the benchmark over the same dates.
        Performance performance = null;
        Double portfolioReturn = null;
        Double benchmarkReturn = null;
        Double recentReturn = null;
        String basis = null;
        Series benchmark = s.histories().get(s.benchmarkSymbol());
        Series account = s.accountValues();
        if (account != null && account.size() >= 5) {
            double[] returns = PortfolioMath.timeWeightedReturnSeries(account.values(), s.cashFlows());
            if (returns.length == account.size() - 1) {
                basis = "ACCOUNT_VALUE_TIME_WEIGHTED";
                portfolioReturn = optional(PortfolioMath.timeWeightedReturn(account.values(), s.cashFlows()));
                performance = rebase(account.dates(), compound(returns), benchmark, s.benchmarkSymbol(), basis);
                recentReturn = windowReturn(returns, 21);
            }
        }
        if (portfolioReturn == null && historyOk) {
            basis = "CURRENT_HOLDINGS_HISTORICAL";
            int window = Math.min(portfolioReturns.length, 63);
            double[] tail = java.util.Arrays.copyOfRange(portfolioReturns, portfolioReturns.length - window,
                    portfolioReturns.length);
            portfolioReturn = windowReturn(tail, window);
            recentReturn = windowReturn(portfolioReturns, 21);
            List<String> dates = alignedDates.subList(alignedDates.size() - window, alignedDates.size());
            double[] levels = new double[window];
            double level = 1;
            for (int i = 0; i < window; i++) {
                level *= 1 + tail[i];
                levels[i] = level;
            }
            performance = rebase(dates, prepend(levels), benchmark, s.benchmarkSymbol(), basis,
                    alignedDates.get(alignedDates.size() - window - 1));
            notes.add("Performance reflects today's holdings applied to past prices, not your actual trade timing.");
        }
        if (performance != null && performance.benchmark() != null && performance.benchmark().length >= 2) {
            double[] b = performance.benchmark();
            benchmarkReturn = b[b.length - 1] / b[0] - 1;
        } else {
            unavailable.put("benchmarkReturn", "Benchmark " + s.benchmarkSymbol() + " history is not available.");
        }
        if (portfolioReturn == null) unavailable.put("portfolioReturn", "Not enough history to measure performance.");
        if (recentReturn == null) unavailable.put("recentReturn", "Not enough history to measure recent performance.");

        // Per-holding views.
        List<HoldingView> views = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Holding h = sorted.get(i);
            Double periodReturn = null;
            Map<String, Double> series = byDate.get(h.symbol());
            if (series != null && alignedDates.size() > 21) {
                double last = series.get(alignedDates.get(alignedDates.size() - 1));
                double first = series.get(alignedDates.get(alignedDates.size() - 22));
                if (first > 0) periodReturn = (last / first - 1) * 100;
            }
            views.add(new HoldingView(h.symbol(), sector(h), h.quantity(), h.value(), weights[i],
                    h.dailyChange() == null ? null : h.dailyChange() * 100,
                    h.averageCost() > 0 ? (h.price() / h.averageCost() - 1) * 100 : null, periodReturn));
        }

        Scores scores = scores(weights, hhi, sectors, sectorsKnown, maxHolding, maxSector, avgCorrelation,
                volatility, drawdown, recentReturn, cashWeight, sorted.size());
        DataQuality quality = new DataQuality(byDate.size(), sorted.size(), observations, notes);
        return new PortfolioAnalytics(s.asOf() == null ? Instant.now() : s.asOf(), false, total, s.cash(), invested,
                cashWeight, views, sectors, maxHolding, maxSector, hhi, volatility, drawdown, sharpe, avgCorrelation,
                portfolioReturn, benchmarkReturn, s.benchmarkSymbol(), recentReturn, basis, correlation, performance,
                scores, unavailable, quality);
    }

    private PortfolioAnalytics emptyResult(PortfolioSnapshot s, double total, Map<String, String> unavailable) {
        for (String metric : List.of("volatility", "maxDrawdown", "sharpeRatio", "correlation", "portfolioReturn",
                "benchmarkReturn", "recentReturn", "healthScore", "diversificationScore", "riskClassification")) {
            unavailable.put(metric, "No invested holdings.");
        }
        double cashWeight = total > 0 ? s.cash() / total : 0;
        return new PortfolioAnalytics(s.asOf() == null ? Instant.now() : s.asOf(), true, total, s.cash(), 0,
                cashWeight, List.of(), List.of(), null, null, null, null, null, null, null, null, null,
                s.benchmarkSymbol(), null, null, null, null,
                new Scores(null, null, null, null, List.of(), List.of(), List.of(), FORMULA), unavailable,
                new DataQuality(0, 0, 0, List.of("Place a trade to unlock portfolio analytics.")));
    }

    private Scores scores(double[] weights, Double hhi, List<SectorView> sectors, boolean sectorsKnown,
            double maxHolding, Double maxSector, Double avgCorrelation, Double volatility, Double drawdown,
            Double recentReturn, double cashWeight, int count) {
        List<Factor> div = new ArrayList<>();
        div.add(new Factor("Holding spread", hhi == null ? null : spread(hhi), 0.35,
                hhi == null ? "Unavailable" : "Concentration index " + pct(hhi)));
        Double sectorHhi = sectorsKnown ? PortfolioMath.hhi(sectors.stream().mapToDouble(SectorView::weight).toArray())
                .orElse(Double.NaN) : null;
        div.add(new Factor("Sector spread", sectorHhi == null || sectorHhi.isNaN() ? null : spread(sectorHhi), 0.25,
                sectorHhi == null ? "Sector data unavailable" : "Sector concentration index " + pct(sectorHhi)));
        div.add(new Factor("Correlation", avgCorrelation == null ? null : 100 * (1 - clamp(avgCorrelation)), 0.25,
                avgCorrelation == null ? "Unavailable" : "Average pairwise correlation " + String.format("%.2f", avgCorrelation)));
        div.add(new Factor("Number of holdings", 100.0 * Math.min(count, 8) / 8, 0.15, count + " holding(s)"));
        Double diversification = weightedScore(div);

        List<Factor> risk = new ArrayList<>();
        risk.add(new Factor("Volatility", volatility == null ? null : 100 * clamp(volatility / 0.40), 0.30,
                volatility == null ? "Unavailable" : "Annualized volatility " + pct(volatility)));
        risk.add(new Factor("Drawdown", drawdown == null ? null : 100 * clamp(drawdown / 0.30), 0.20,
                drawdown == null ? "Unavailable" : "Maximum drawdown " + pct(drawdown)));
        risk.add(new Factor("Top holding", 100 * clamp((maxHolding - 0.10) / 0.60), 0.20,
                "Largest holding " + pct(maxHolding) + " of invested assets"));
        risk.add(new Factor("Top sector", maxSector == null ? null : 100 * clamp((maxSector - 0.25) / 0.65), 0.10,
                maxSector == null ? "Sector data unavailable" : "Largest sector " + pct(maxSector)));
        risk.add(new Factor("Correlation", avgCorrelation == null ? null : 100 * clamp(avgCorrelation), 0.10,
                avgCorrelation == null ? "Unavailable" : "Average pairwise correlation " + String.format("%.2f", avgCorrelation)));
        risk.add(new Factor("Recent return", recentReturn == null ? null : 100 * clamp(-recentReturn / 0.15), 0.10,
                recentReturn == null ? "Unavailable" : "Recent return " + pct(recentReturn)));
        Double riskRaw = weightedScore(risk);
        Double riskScore = riskRaw == null ? null : riskRaw * (1 - 0.5 * clamp(cashWeight));
        String riskClass = riskScore == null ? null : classify(riskScore);

        double cashScore = cashWeight < 0.02 ? 50 + 50 * cashWeight / 0.02
                : cashWeight <= 0.30 ? 100 : Math.max(0, 100 - (cashWeight - 0.30) / 0.50 * 100);
        List<Factor> health = new ArrayList<>();
        health.add(new Factor("Diversification", diversification, 0.45,
                diversification == null ? "Unavailable" : String.format("Diversification score %.0f", diversification)));
        health.add(new Factor("Risk (inverted)", riskScore == null ? null : 100 - riskScore, 0.40,
                riskScore == null ? "Unavailable" : String.format("Risk score %.0f", riskScore)));
        health.add(new Factor("Cash balance", cashScore, 0.15, "Cash " + pct(cashWeight) + " of the account"));
        Double healthScore = weightedScore(health);
        return new Scores(healthScore, diversification, riskScore, riskClass, health, div, risk, FORMULA);
    }

    public static String classify(double riskScore) {
        return riskScore < 25 ? "LOW" : riskScore < 50 ? "MODERATE" : riskScore < 75 ? "HIGH" : "VERY_HIGH";
    }

    private static Double weightedScore(List<Factor> factors) {
        double sum = 0, weight = 0;
        for (Factor f : factors) {
            if (f.score() == null || f.score().isNaN()) continue;
            sum += f.score() * f.weight();
            weight += f.weight();
        }
        return weight == 0 ? null : sum / weight;
    }

    private static double spread(double hhi) {
        return 100 * clamp((1 - hhi) / 0.8);
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static String pct(double v) {
        return String.format("%.1f%%", v * 100);
    }

    private static Double optional(OptionalDouble v) {
        return v.isPresent() && Double.isFinite(v.getAsDouble()) ? v.getAsDouble() : null;
    }

    static String sector(Holding h) {
        return h.sector() == null || h.sector().isBlank() ? UNCLASSIFIED : h.sector();
    }

    private static Map<String, Double> toMap(Series series) {
        Map<String, Double> out = new TreeMap<>();
        for (int i = 0; i < series.size(); i++) out.put(series.dates().get(i), series.values()[i]);
        return out;
    }

    private static List<String> commonDates(Map<String, Map<String, Double>> byDate, int max) {
        List<String> dates = null;
        for (Map<String, Double> m : byDate.values()) {
            if (dates == null) dates = new ArrayList<>(m.keySet());
            else dates.retainAll(m.keySet());
        }
        if (dates == null) return List.of();
        return dates.size() > max ? dates.subList(dates.size() - max, dates.size()) : dates;
    }

    private static double[] prices(Map<String, Double> series, List<String> dates) {
        return dates.stream().mapToDouble(series::get).toArray();
    }

    private static double[] compound(double[] returns) {
        double[] levels = new double[returns.length + 1];
        levels[0] = 1;
        for (int i = 0; i < returns.length; i++) levels[i + 1] = levels[i] * (1 + returns[i]);
        return levels;
    }

    private static double[] prepend(double[] levels) {
        double[] out = new double[levels.length + 1];
        out[0] = 1;
        System.arraycopy(levels, 0, out, 1, levels.length);
        return out;
    }

    private static Double windowReturn(double[] returns, int window) {
        if (returns.length < Math.min(window, 5)) return null;
        int from = Math.max(0, returns.length - window);
        double growth = 1;
        for (int i = from; i < returns.length; i++) growth *= 1 + returns[i];
        return growth - 1;
    }

    private static Performance rebase(List<String> dates, double[] levels, Series benchmark, String symbol,
            String basis) {
        return rebase(dates, levels, benchmark, symbol, basis, null);
    }

    /** {@code levels} has one more entry than {@code dates} when {@code startDate} is given. */
    private static Performance rebase(List<String> dates, double[] levels, Series benchmark, String symbol,
            String basis, String startDate) {
        List<String> axis = new ArrayList<>();
        if (startDate != null) axis.add(startDate);
        axis.addAll(dates);
        if (axis.size() != levels.length) {
            axis = new ArrayList<>(dates);
            if (axis.size() != levels.length) return null;
        }
        double[] portfolio = new double[levels.length];
        for (int i = 0; i < levels.length; i++) portfolio[i] = levels[i] / levels[0] * 100;
        double[] bench = null;
        if (benchmark != null && benchmark.size() > 1) {
            Map<String, Double> b = toMap(benchmark);
            bench = new double[axis.size()];
            double carry = Double.NaN;
            for (int i = 0; i < axis.size(); i++) {
                Double v = b.get(axis.get(i));
                if (v == null) {
                    var floor = ((TreeMap<String, Double>) b).floorEntry(axis.get(i));
                    v = floor == null ? null : floor.getValue();
                }
                if (v != null) carry = v;
                bench[i] = carry;
            }
            if (Double.isNaN(bench[0]) || bench[0] <= 0) bench = null;
            else {
                double base = bench[0];
                for (int i = 0; i < bench.length; i++) bench[i] = bench[i] / base * 100;
            }
        }
        return new Performance(axis, portfolio, bench, symbol, basis);
    }
}
