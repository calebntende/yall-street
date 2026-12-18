package com.neueda.leap.insights;

import com.neueda.leap.insights.NeuralInsightService.NeuralView;
import com.neueda.leap.insights.PortfolioAnalytics.HoldingView;
import com.neueda.leap.insights.PortfolioAnalytics.SectorView;
import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import com.neueda.leap.insights.WhatIf.Addition;
import com.neueda.leap.insights.WhatIf.HoldingLine;
import com.neueda.leap.insights.WhatIf.Reduction;
import com.neueda.leap.insights.WhatIf.Request;
import com.neueda.leap.insights.WhatIf.Response;
import com.neueda.leap.insights.WhatIf.Scenario;
import com.neueda.leap.insights.WhatIf.SectorLine;
import com.neueda.leap.insights.WhatIf.SectorShock;
import com.neueda.leap.insights.WhatIf.State;
import com.neueda.leap.insights.WhatIf.StockShock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only what-if analysis: applies hypothetical price shocks and trades to a copy of the user's portfolio and
 * recomputes the same analytics and neural assessment. Nothing is persisted, no orders are placed and no events are
 * published.
 */
@Service
public class WhatIfService {

    static final double MIN_SHOCK = -90;
    static final double MAX_SHOCK = 500;
    static final int MAX_ITEMS = 20;
    private static final Pattern SYMBOL = Pattern.compile("^[A-Z.\\-]{1,10}$");
    private static final double EPS = 1e-9;

    public static final List<Scenario> SCENARIOS = List.of(
            new Scenario("TECH_CORRECTION", "Tech correction",
                    "Technology holdings fall 15% and Communication Services holdings fall 8%."),
            new Scenario("BROAD_DOWNTURN", "Broad market downturn", "Every holding falls 10%."),
            new Scenario("RALLY", "Market rally", "Every holding rises 10%."),
            new Scenario("LARGEST_HOLDING_DECLINE", "Largest holding declines", "Your largest holding falls 20%."),
            new Scenario("INCREASED_DIVERSIFICATION", "Increase diversification",
                    "Sell 25% of your largest holding and put the proceeds into SPY (needs an SPY quote)."));

    private final PortfolioSnapshotLoader loader;
    private final PortfolioAnalyticsCalculator calculator;
    private final NeuralInsightService neural;
    private final SectorCatalog sectors;
    private final InsightProperties props;

    public WhatIfService(PortfolioSnapshotLoader loader, PortfolioAnalyticsCalculator calculator,
            NeuralInsightService neural, SectorCatalog sectors, InsightProperties props) {
        this.loader = loader;
        this.calculator = calculator;
        this.neural = neural;
        this.sectors = sectors;
        this.props = props;
    }

    @Transactional(readOnly = true)
    public Response simulate(long userId, Request request) {
        PortfolioSnapshot before = loader.load(userId);
        return simulate(before, request == null ? new Request(null, null, null, null, null, null) : request);
    }

    /** Pure core, used directly by tests with a hand-built snapshot. */
    Response simulate(PortfolioSnapshot before, Request request) {
        List<String> assumptions = new ArrayList<>(List.of(
                "Price shocks apply instantly and do not change historical volatility or correlation, which are re-weighted "
                        + "from past returns at the hypothetical portfolio weights.",
                "Trades fill at the latest quoted price with no fees or slippage and are not placed or saved.",
                "Neural and rule risk are educational estimates, not predictions."));
        List<String> warnings = new ArrayList<>();
        Request req = resolveScenario(before, request);
        validate(req);

        Map<String, double[]> book = new LinkedHashMap<>(); // symbol -> {quantity, averageCost, price}
        Map<String, String> sectorOf = new HashMap<>();
        for (Holding h : before.holdings()) {
            book.put(h.symbol(), new double[] {h.quantity(), h.averageCost(), h.price()});
            sectorOf.put(h.symbol(), h.sector());
        }
        double cash = before.cash();

        for (Reduction r : nz(req.reductions())) {
            double[] pos = book.get(r.symbol());
            if (pos == null) throw bad("You do not hold " + r.symbol() + ", so it cannot be reduced.");
            double sold = pos[0] * r.percent() / 100.0;
            cash += sold * pos[2];
            pos[0] -= sold;
        }
        for (Addition a : nz(req.additions())) {
            if (a.amount() > cash + EPS) {
                throw bad("Insufficient cash: adding " + a.symbol() + " needs " + money(a.amount()) + " but only "
                        + money(cash) + " is available.");
            }
            double[] pos = book.get(a.symbol());
            double price = pos != null ? pos[2] : loader.price(a.symbol())
                    .orElseThrow(() -> bad("No price is available for " + a.symbol() + "."));
            double qty = a.amount() / price;
            if (pos == null) {
                book.put(a.symbol(), new double[] {qty, price, price});
                sectorOf.put(a.symbol(), sectors.sectorOf(a.symbol()));
            } else {
                pos[1] = (pos[0] * pos[1] + qty * price) / (pos[0] + qty);
                pos[0] += qty;
            }
            cash -= a.amount();
        }

        double market = factor(req.marketShockPercent());
        Map<String, Double> bySector = new HashMap<>();
        nz(req.sectorShocks()).forEach(s -> bySector.merge(s.sector(), factor(s.percent()), (x, y) -> x * y));
        Map<String, Double> bySymbol = new HashMap<>();
        nz(req.stockShocks()).forEach(s -> bySymbol.merge(s.symbol(), factor(s.percent()), (x, y) -> x * y));

        List<Holding> hypo = new ArrayList<>();
        Map<String, PortfolioSnapshot.Series> histories = new LinkedHashMap<>(before.histories());
        for (var e : book.entrySet()) {
            double[] pos = e.getValue();
            if (pos[0] <= EPS) continue;
            String sector = sectorOf.get(e.getKey());
            double price = pos[2] * market * bySector.getOrDefault(sector, 1.0) * bySymbol.getOrDefault(e.getKey(), 1.0);
            hypo.add(new Holding(e.getKey(), pos[0], pos[1], price, null, sector));
            if (!histories.containsKey(e.getKey())) loader.history(e.getKey()).ifPresent(s -> histories.put(e.getKey(), s));
        }
        PortfolioSnapshot after = new PortfolioSnapshot(before.asOf(), cash, hypo, histories, before.benchmarkSymbol(),
                before.accountValues(), before.cashFlows(), before.tradesLast30Days(), before.baselineTradesPer30Days(),
                before.volumeRatios(), before.previousHhi());

        PortfolioAnalytics a0 = calculator.compute(before);
        PortfolioAnalytics a1 = calculator.compute(after);
        State s0 = state(before, a0, neural.assess(a0, before));
        State s1 = state(after, a1, neural.assess(a1, after));
        if (hypo.stream().anyMatch(h -> !histories.containsKey(h.symbol()))) {
            warnings.add("Some holdings have no price history, so volatility and correlation use the remaining holdings.");
        }

        Map<String, Double> changes = new LinkedHashMap<>();
        changes.put("totalValue", s1.totalValue() - s0.totalValue());
        changes.put("totalValuePercent", s0.totalValue() > 0 ? (s1.totalValue() / s0.totalValue() - 1) * 100 : null);
        put(changes, "diversificationScore", s0.diversificationScore(), s1.diversificationScore());
        put(changes, "riskScore", s0.riskScore(), s1.riskScore());
        put(changes, "maxHoldingWeight", s0.maxHoldingWeight(), s1.maxHoldingWeight());
        put(changes, "volatility", s0.volatility(), s1.volatility());
        Map<String, String> unavailable = new LinkedHashMap<>(a1.unavailable());
        return new Response(req.scenario(), s0, s1, changes, assumptions, warnings, unavailable);
    }

    private static void put(Map<String, Double> out, String key, Double a, Double b) {
        if (a != null && b != null) out.put(key, b - a);
    }

    private State state(PortfolioSnapshot s, PortfolioAnalytics a, NeuralView nn) {
        double cost = s.holdings().stream().mapToDouble(h -> h.quantity() * h.averageCost()).sum();
        double invested = s.invested();
        double pnl = invested - cost;
        List<HoldingLine> lines = a.holdings().stream().map(h -> new HoldingLine(h.symbol(), h.sector(), h.quantity(),
                h.quantity() > 0 ? h.value() / h.quantity() : 0, h.value(), h.weight())).toList();
        List<SectorLine> sectorLines = a.sectors().stream()
                .map(v -> new SectorLine(v.sector(), v.value(), v.weight())).toList();
        var sc = a.scores();
        return new State(a.totalValue(), invested, s.cash(), pnl, cost > 0 ? pnl / cost * 100 : null,
                sc == null ? null : sc.diversificationScore(), sc == null ? null : sc.healthScore(),
                sc == null ? null : sc.riskScore(), sc == null ? null : sc.riskClass(),
                nn.risk() == null ? null : nn.risk().riskClass(), a.maxHoldingWeight(), a.maxSectorWeight(), a.hhi(),
                a.volatility(), a.averageCorrelation(), lines, sectorLines);
    }

    private Request resolveScenario(PortfolioSnapshot before, Request r) {
        if (r.scenario() == null || r.scenario().isBlank()) return r;
        String id = r.scenario().toUpperCase(Locale.ROOT);
        if (SCENARIOS.stream().noneMatch(s -> s.id().equals(id))) throw bad("Unknown scenario: " + r.scenario());
        Holding largest = before.holdings().stream().max(Comparator.comparingDouble(Holding::value)).orElse(null);
        return switch (id) {
            case "TECH_CORRECTION" -> new Request(null, List.of(new SectorShock("Technology", -15.0),
                    new SectorShock("Communication Services", -8.0)), null, null, null, id);
            case "BROAD_DOWNTURN" -> new Request(-10.0, null, null, null, null, id);
            case "RALLY" -> new Request(10.0, null, null, null, null, id);
            case "LARGEST_HOLDING_DECLINE" -> {
                if (largest == null) throw bad("You have no holdings to simulate.");
                yield new Request(null, null, List.of(new StockShock(largest.symbol(), -20.0)), null, null, id);
            }
            default -> {
                if (largest == null) throw bad("You have no holdings to simulate.");
                double proceeds = largest.value() * 0.25;
                if (loader.price("SPY").isEmpty()) throw bad("No SPY quote is available for this scenario.");
                yield new Request(null, null, null, List.of(new Addition("SPY", proceeds)),
                        List.of(new Reduction(largest.symbol(), 25.0)), id);
            }
        };
    }

    private void validate(Request r) {
        if (r.marketShockPercent() != null) checkShock(r.marketShockPercent());
        if (nz(r.sectorShocks()).size() > MAX_ITEMS || nz(r.stockShocks()).size() > MAX_ITEMS
                || nz(r.additions()).size() > MAX_ITEMS || nz(r.reductions()).size() > MAX_ITEMS) {
            throw bad("At most " + MAX_ITEMS + " entries are allowed per list.");
        }
        for (SectorShock s : nz(r.sectorShocks())) {
            if (s == null || s.sector() == null || s.sector().isBlank() || s.sector().length() > 60) throw bad("Invalid sector.");
            checkShock(s.percent());
        }
        for (StockShock s : nz(r.stockShocks())) {
            checkSymbol(s == null ? null : s.symbol());
            checkShock(s.percent());
        }
        for (Addition a : nz(r.additions())) {
            checkSymbol(a == null ? null : a.symbol());
            if (a.amount() == null || !Double.isFinite(a.amount()) || a.amount() <= 0 || a.amount() > 1e9) {
                throw bad("Addition amount must be a positive number.");
            }
        }
        for (Reduction x : nz(r.reductions())) {
            checkSymbol(x == null ? null : x.symbol());
            if (x.percent() == null || !Double.isFinite(x.percent()) || x.percent() <= 0 || x.percent() > 100) {
                throw bad("Reduction percent must be between 0 (exclusive) and 100.");
            }
        }
    }

    private static void checkShock(Double pct) {
        if (pct == null || !Double.isFinite(pct) || pct < MIN_SHOCK || pct > MAX_SHOCK) {
            throw bad("Shocks must be between " + (int) MIN_SHOCK + "% and +" + (int) MAX_SHOCK + "%.");
        }
    }

    private static void checkSymbol(String symbol) {
        if (symbol == null || !SYMBOL.matcher(symbol).matches()) throw bad("Invalid symbol.");
    }

    private static double factor(Double pct) {
        return pct == null ? 1.0 : 1.0 + pct / 100.0;
    }

    private static <T> List<T> nz(List<T> l) {
        return l == null ? List.of() : l;
    }

    private static String money(double v) {
        return String.format("$%,.2f", v);
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
