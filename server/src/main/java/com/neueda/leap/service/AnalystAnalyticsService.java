package com.neueda.leap.service;

import com.neueda.leap.repository.ClientActivityProjectionRepository;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.ClassSymbolTotal;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.DailyInstrumentActivity;
import com.neueda.leap.repository.InstrumentActivityProjectionRepository.SymbolTotal;
import com.neueda.leap.repository.TradeActivityRecord;
import com.neueda.leap.repository.TradeHistoryRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AnalystAnalyticsService {

    private static final int PROJECTION_BATCH_SIZE = 250;
    private static final List<Integer> SUPPORTED_RANGES_DAYS = List.of(1, 7, 30, 180, 365, 1825);

    private final TradeHistoryRepository tradeHistoryRepository;
    private final InstrumentActivityProjectionRepository projectionRepository;
    private final ClientActivityProjectionRepository clientProjectionRepository;

    public AnalystAnalyticsService(
            TradeHistoryRepository tradeHistoryRepository,
            InstrumentActivityProjectionRepository projectionRepository,
            ClientActivityProjectionRepository clientProjectionRepository) {
        this.tradeHistoryRepository = tradeHistoryRepository;
        this.projectionRepository = projectionRepository;
        this.clientProjectionRepository = clientProjectionRepository;
    }

    @Scheduled(
            initialDelayString = "${app.analytics.projection-initial-delay-ms:1000}",
            fixedDelayString = "${app.analytics.projection-delay-ms:5000}")
    @Transactional
    public void projectInstrumentActivity() {
        long lastTradeId = projectionRepository.lockLastProjectedTradeId();
        List<TradeActivityRecord> trades = tradeHistoryRepository.findActivityRecordsAfterId(
                lastTradeId, PageRequest.of(0, PROJECTION_BATCH_SIZE));
        if (trades.isEmpty()) return;

        for (TradeActivityRecord trade : trades) {
            boolean sell = "SELL".equalsIgnoreCase(trade.getSide());
            projectionRepository.addExecution(
                    trade.getExecutedAt().toLocalDate(), trade.getSymbol(), sell);
            clientProjectionRepository.addExecution(
                    trade.getExecutedAt().toLocalDate(), trade.getUserId(), sell);
        }
        projectionRepository.advanceCheckpoint(trades.get(trades.size() - 1).getId());
    }

    @Transactional(readOnly = true)
    public InstrumentActivityResponse instrumentActivity(int days) {
        requireSupportedRange(days);
        LocalDate toExclusive = LocalDate.now(MarketHoursService.MARKET_ZONE).plusDays(1);
        LocalDate from = toExclusive.minusDays(days);
        List<DailyInstrumentActivity> rows =
                projectionRepository.findTopSymbolsBetween(from, toExclusive);

        Map<String, List<ActivityPoint>> pointsBySymbol = new LinkedHashMap<>();
        Map<String, Long> totalsBySymbol = new LinkedHashMap<>();
        for (DailyInstrumentActivity row : rows) {
            pointsBySymbol.computeIfAbsent(row.symbol(), ignored -> new ArrayList<>())
                    .add(new ActivityPoint(row.date(), row.executionCount()));
            totalsBySymbol.merge(row.symbol(), row.executionCount(), Long::sum);
        }

        List<InstrumentSeries> series = pointsBySymbol.keySet().stream()
                .map(symbol -> new InstrumentSeries(symbol, totalsBySymbol.get(symbol), pointsBySymbol.get(symbol)))
                .sorted(Comparator.comparingLong(InstrumentSeries::totalExecutions).reversed()
                        .thenComparing(InstrumentSeries::symbol))
                .toList();
        return new InstrumentActivityResponse(from, toExclusive, series);
    }

    @Transactional(readOnly = true)
    public InstrumentRankingResponse instrumentRanking(int days) {
        requireSupportedRange(days);
        LocalDate toExclusive = LocalDate.now(MarketHoursService.MARKET_ZONE).plusDays(1);
        LocalDate from = toExclusive.minusDays(days);
        LocalDate previousFrom = from.minusDays(days);

        List<SymbolTotal> current = projectionRepository.findTotalsBetween(from, toExclusive);
        List<SymbolTotal> previous = projectionRepository.findTotalsBetween(previousFrom, from);
        Map<String, Long> previousCounts = new HashMap<>();
        Map<String, Integer> previousRanks = new HashMap<>();
        for (int index = 0; index < previous.size(); index++) {
            previousCounts.put(previous.get(index).symbol(), previous.get(index).executionCount());
            previousRanks.put(previous.get(index).symbol(), index + 1);
        }

        long total = current.stream().mapToLong(SymbolTotal::executionCount).sum();
        List<RankedInstrument> instruments = new ArrayList<>();
        for (int index = 0; index < current.size(); index++) {
            SymbolTotal row = current.get(index);
            double share = Math.round(row.executionCount() * 1000.0 / total) / 10.0;
            instruments.add(new RankedInstrument(
                    index + 1,
                    row.symbol(),
                    row.executionCount(),
                    row.buyCount(),
                    row.sellCount(),
                    share,
                    previousCounts.getOrDefault(row.symbol(), 0L),
                    previousRanks.get(row.symbol())));
        }
        return new InstrumentRankingResponse(from, toExclusive, previousFrom, total, instruments);
    }

    @Transactional(readOnly = true)
    public InstrumentClassResponse instrumentClasses(int days) {
        requireSupportedRange(days);
        LocalDate toExclusive = LocalDate.now(MarketHoursService.MARKET_ZONE).plusDays(1);
        LocalDate from = toExclusive.minusDays(days);
        LocalDate previousFrom = from.minusDays(days);

        List<InstrumentClass> current = aggregateClasses(
                projectionRepository.findClassSymbolTotalsBetween(from, toExclusive));
        Map<String, InstrumentClass> previous = new HashMap<>();
        List<InstrumentClass> previousClasses = aggregateClasses(
                projectionRepository.findClassSymbolTotalsBetween(previousFrom, from));
        for (int index = 0; index < previousClasses.size(); index++) {
            previous.put(previousClasses.get(index).assetClass(), previousClasses.get(index));
        }

        long total = current.stream().mapToLong(InstrumentClass::executionCount).sum();
        List<RankedClass> classes = new ArrayList<>();
        for (int index = 0; index < current.size(); index++) {
            InstrumentClass row = current.get(index);
            InstrumentClass before = previous.get(row.assetClass());
            classes.add(new RankedClass(
                    index + 1,
                    row.assetClass(),
                    row.executionCount(),
                    row.buyCount(),
                    row.sellCount(),
                    Math.round(row.executionCount() * 1000.0 / total) / 10.0,
                    row.instrumentCount(),
                    row.topSymbol(),
                    before == null ? 0 : before.executionCount()));
        }
        return new InstrumentClassResponse(from, toExclusive, previousFrom, total, classes);
    }

    // Input is ordered by executions descending, so the first symbol seen per class is its top one.
    private static List<InstrumentClass> aggregateClasses(List<ClassSymbolTotal> rows) {
        Map<String, InstrumentClass> byClass = new LinkedHashMap<>();
        for (ClassSymbolTotal row : rows) {
            byClass.merge(
                    row.assetClass(),
                    new InstrumentClass(row.assetClass(), row.executionCount(), row.buyCount(),
                            row.sellCount(), 1, row.symbol()),
                    (left, right) -> new InstrumentClass(left.assetClass(),
                            left.executionCount() + right.executionCount(),
                            left.buyCount() + right.buyCount(),
                            left.sellCount() + right.sellCount(),
                            left.instrumentCount() + 1,
                            left.topSymbol()));
        }
        return byClass.values().stream()
                .sorted(Comparator.comparingLong(InstrumentClass::executionCount).reversed()
                        .thenComparing(InstrumentClass::assetClass))
                .toList();
    }

    static void requireSupportedRange(int days) {
        if (!SUPPORTED_RANGES_DAYS.contains(days)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Days must be one of 1, 7, 30, 180, 365 or 1825.");
        }
    }

    public record InstrumentRankingResponse(
            LocalDate from,
            LocalDate toExclusive,
            LocalDate previousFrom,
            long totalExecutions,
            List<RankedInstrument> instruments) {}

    public record RankedInstrument(
            int rank,
            String symbol,
            long executionCount,
            long buyCount,
            long sellCount,
            double sharePercent,
            long previousExecutionCount,
            Integer previousRank) {}

    public record InstrumentActivityResponse(
            LocalDate from,
            LocalDate toExclusive,
            List<InstrumentSeries> series) {}

    public record InstrumentSeries(String symbol, long totalExecutions, List<ActivityPoint> points) {}

    public record ActivityPoint(LocalDate date, long executionCount) {}

    private record InstrumentClass(
            String assetClass, long executionCount, long buyCount, long sellCount,
            int instrumentCount, String topSymbol) {}

    public record InstrumentClassResponse(
            LocalDate from,
            LocalDate toExclusive,
            LocalDate previousFrom,
            long totalExecutions,
            List<RankedClass> classes) {}

    public record RankedClass(
            int rank,
            String assetClass,
            long executionCount,
            long buyCount,
            long sellCount,
            double sharePercent,
            int instrumentCount,
            String topSymbol,
            long previousExecutionCount) {}
}
