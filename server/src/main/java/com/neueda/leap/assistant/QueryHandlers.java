package com.neueda.leap.assistant;

import com.neueda.leap.assistant.FinancialData.Chart;
import com.neueda.leap.assistant.IntentClassifier.Intent;
import com.neueda.leap.service.MarketIndicesService.IndexQuote;
import com.neueda.leap.service.MarketIndicesService.Snapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The read-only query handlers. Each delegates to {@link FinancialData}, which reuses existing repositories and services. */
final class QueryHandlers {

    private QueryHandlers() {}

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object o) {
        return (List<Map<String, Object>>) o;
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private static List<QueryHandler.Source> sources(FinancialData.Result... results) {
        List<QueryHandler.Source> out = new ArrayList<>();
        for (var r : results) out.add(new QueryHandler.Source(r.source(), r.asOf()));
        return out;
    }

    private static final String NO_HOLDINGS = "You don't hold any positions yet, so there is nothing to analyze.";

    @Component
    static class PortfolioPerformance implements QueryHandler {
        private final FinancialData data;

        PortfolioPerformance(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.PORTFOLIO_PERFORMANCE; }

        public Result handle(Request req) {
            var r = data.portfolio(req.user(), true);
            if (r.source() == null) return Result.fail(intent(), "I couldn't load your portfolio right now.");
            Map<String, Object> d = map(r.data());
            if (num(d.get("positionCount")) == 0 && num(d.get("cash")) == 0) return Result.fail(intent(), NO_HOLDINGS);
            Map<String, Object> facts = new LinkedHashMap<>(d);
            facts.remove("positions");
            facts.put("incomplete", d.containsKey("positionsWithoutPrice"));
            return new Result(intent(), facts, sources(r), null, null);
        }
    }

    @Component
    static class PortfolioChanges implements QueryHandler {
        private final PortfolioChangesService changes;

        PortfolioChanges(PortfolioChangesService changes) { this.changes = changes; }

        public Intent intent() { return Intent.PORTFOLIO_CHANGES; }

        public Result handle(Request req) {
            return changes.changes(req.user());
        }
    }

    @Component
    static class BenchmarkComparison implements QueryHandler {
        private final FinancialData data;

        BenchmarkComparison(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.BENCHMARK_COMPARISON; }

        public Result handle(Request req) {
            var portfolio = data.portfolio(req.user(), true);
            var market = data.marketIndices();
            Snapshot snapshot = (Snapshot) market.data();
            List<IndexQuote> available = snapshot.indices().stream().filter(i -> i.value() != null && i.changePercent() != null).toList();
            if (available.isEmpty()) return Result.fail(intent(), "Market index data isn't available right now, so I can't compare. Please try again shortly.");
            var chosen = req.entities().benchmark();
            if (chosen != null) {
                available = available.stream().filter(i -> i.name().equals(chosen.name())).toList();
                if (available.isEmpty()) return Result.fail(intent(), chosen.name() + " data isn't available right now.");
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("marketStatus", snapshot.marketStatus());
            List<Map<String, Object>> idx = new ArrayList<>();
            for (IndexQuote i : available) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", i.name());
                row.put("value", i.value());
                row.put("changePercent", i.changePercent());
                row.put("proxy", i.proxy() ? i.proxySymbol() : null);
                idx.add(row);
            }
            facts.put("indices", idx);

            List<String> labels = new ArrayList<>();
            List<Double> values = new ArrayList<>();
            boolean hasPortfolio = portfolio.source() != null && num(map(portfolio.data()).get("positionCount")) > 0;
            if (hasPortfolio) {
                double daily = num(map(portfolio.data()).get("dailyChangePercent"));
                facts.put("portfolioDailyPercent", daily);
                labels.add("Your portfolio");
                values.add(daily);
            }
            idx.forEach(row -> { labels.add((String) row.get("name")); values.add(num(row.get("changePercent"))); });

            if (chosen != null && req.entities().rangeExplicit() && !req.entities().daily()) {
                var history = data.history(chosen.proxy(), req.entities().range());
                if (history.source() != null) {
                    facts.put("range", req.entities().range());
                    facts.put("benchmarkRangeReturn", map(history.data()).get("returnPercent"));
                    facts.put("rangeBenchmark", chosen.name());
                    facts.put("approximate", req.entities().approximate());
                }
            }
            Chart chart = new Chart("bar", "Today's change", "%", labels, List.of(new Chart.Line("Change %", values)));
            List<QueryHandler.Source> src = hasPortfolio ? sources(market, portfolio) : sources(market);
            return new Result(intent(), facts, src, chart, null);
        }
    }

    @Component
    static class BestWorstHoldings implements QueryHandler {
        private final FinancialData data;

        BestWorstHoldings(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.BEST_WORST; }

        public Result handle(Request req) {
            var r = data.portfolio(req.user(), false);
            if (r.source() == null) return Result.fail(intent(), "I couldn't load your portfolio right now.");
            List<Map<String, Object>> positions = new ArrayList<>(rows(map(r.data()).get("positions")));
            if (positions.isEmpty()) return Result.fail(intent(), NO_HOLDINGS);
            boolean daily = req.entities().daily();
            String key = daily ? "dailyChangePercent" : "gainLossPercent";
            positions.sort(Comparator.comparingDouble((Map<String, Object> p) -> num(p.get(key))).reversed());
            List<Map<String, Object>> ranked = new ArrayList<>();
            for (var p : positions) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("symbol", p.get("symbol"));
                row.put("percent", num(p.get(key)));
                row.put("amount", p.get("gainLossVsCost"));
                ranked.add(row);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("basis", daily ? "today" : "versus your cost");
            facts.put("ranked", ranked);
            List<Map<String, Object>> shown = ranked.subList(0, Math.min(10, ranked.size()));
            Chart chart = new Chart("bar", daily ? "Holdings, change today" : "Holdings, gain/loss vs cost", "%",
                    shown.stream().map(p -> (String) p.get("symbol")).toList(), List.of(new Chart.Line("Return %", shown.stream().map(p -> num(p.get("percent"))).toList())));
            return new Result(intent(), facts, sources(r), chart, null);
        }
    }

    @Component
    static class AllocationConcentration implements QueryHandler {
        private final FinancialData data;

        AllocationConcentration(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.ALLOCATION; }

        public Result handle(Request req) {
            var r = data.portfolio(req.user(), true);
            if (r.source() == null) return Result.fail(intent(), "I couldn't load your portfolio right now.");
            Map<String, Object> d = map(r.data());
            List<Map<String, Object>> positions = rows(d.get("positions"));
            if (positions.isEmpty()) return Result.fail(intent(), NO_HOLDINGS);
            double hhi = num(d.get("concentrationIndex"));
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("positions", positions.stream().limit(5).map(p -> Map.of("symbol", p.get("symbol"), "weight", p.get("weightPercent"))).toList());
            facts.put("positionCount", d.get("positionCount"));
            facts.put("cashPercent", d.get("cashPercent"));
            facts.put("largestPositionPercent", d.get("largestPositionPercent"));
            facts.put("largestSymbol", positions.get(0).get("symbol"));
            facts.put("concentrationIndex", hhi);
            facts.put("level", hhi < 0.15 ? "well diversified" : hhi < 0.25 ? "moderately concentrated" : "highly concentrated");
            List<String> labels = new ArrayList<>(positions.stream().map(p -> (String) p.get("symbol")).toList());
            List<Double> weights = new ArrayList<>(positions.stream().map(p -> num(p.get("weightPercent"))).toList());
            labels.add("Cash");
            weights.add(num(d.get("cashPercent")));
            Chart chart = new Chart("bar", "Allocation", "% of account", labels, List.of(new Chart.Line("Weight %", weights)));
            return new Result(intent(), facts, sources(r), chart, null);
        }
    }

    @Component
    static class StockHistory implements QueryHandler {
        private final FinancialData data;

        StockHistory(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.STOCK_HISTORY; }

        public Result handle(Request req) {
            if (req.entities().symbols().isEmpty()) return Result.fail(intent(), "Which stock do you mean? Try a ticker such as AAPL, or a company name.");
            String symbol = req.entities().symbols().get(0);
            String range = req.entities().range();
            var history = data.history(symbol, range);
            if (history.source() == null) return Result.fail(intent(), String.valueOf(map(history.data()).get("error")));
            Map<String, Object> facts = new LinkedHashMap<>(map(history.data()));
            facts.remove("samples");
            facts.put("approximate", req.entities().approximate());
            var quote = data.stockQuote(symbol);
            if (quote.source() != null) {
                facts.put("name", map(quote.data()).get("name"));
                facts.put("dailyChangePercent", map(quote.data()).get("dailyChangePercent"));
                facts.put("simulated", map(quote.data()).get("simulated"));
                return new Result(intent(), facts, sources(history, quote), history.chart(), null);
            }
            return new Result(intent(), facts, sources(history), history.chart(), null);
        }
    }

    @Component
    static class StockComparison implements QueryHandler {
        private final FinancialData data;

        StockComparison(FinancialData data) { this.data = data; }

        public Intent intent() { return Intent.STOCK_COMPARISON; }

        public Result handle(Request req) {
            List<String> symbols = req.entities().symbols();
            if (symbols.size() < 2) return Result.fail(intent(), "Tell me which two stocks to compare, for example \"Compare AAPL and MSFT\".");
            var r = data.compare(symbols.subList(0, Math.min(4, symbols.size())), req.entities().range());
            if (r.source() == null) return Result.fail(intent(), String.valueOf(map(r.data()).get("error")));
            Map<String, Object> facts = new LinkedHashMap<>(map(r.data()));
            facts.put("approximate", req.entities().approximate());
            return new Result(intent(), facts, sources(r), r.chart(), null);
        }
    }

    @Component
    static class Terminology implements QueryHandler {

        public Intent intent() { return Intent.GLOSSARY; }

        public Result handle(Request req) {
            return Glossary.find(req.text())
                    .map(e -> new Result(intent(), Map.<String, Object>of("term", e.term(), "definition", e.definition()),
                            List.of(new Source("Y'all Street glossary (general education)", null)), null, null))
                    .orElseGet(() -> Result.fail(intent(), "I don't have a definition for that term yet."));
        }
    }
}
