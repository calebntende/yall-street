package com.neueda.leap.insights;

import com.neueda.leap.insights.PortfolioSnapshot.Holding;
import com.neueda.leap.insights.ml.AnomalyAssessment;
import com.neueda.leap.insights.ml.FeatureSpec;
import com.neueda.leap.insights.ml.ModelInfo;
import com.neueda.leap.insights.ml.ModelInferenceService;
import com.neueda.leap.insights.ml.RiskAssessment;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Builds the model inputs from computed analytics and runs the networks. A metric that cannot be computed is passed as
 * NaN, which the model replaces with its training mean; every such input is listed in {@code missingInputs}.
 */
@Component
public class NeuralInsightService {

    /** Neural result for one portfolio; the assessments are empty when the corresponding model is unavailable. */
    public record NeuralView(
            boolean riskModelAvailable,
            boolean anomalyModelAvailable,
            RiskAssessment risk,
            AnomalyAssessment anomaly,
            Map<String, Double> riskInputs,
            Map<String, Double> anomalyInputs,
            List<String> missingInputs,
            String ruleRiskClass,
            Boolean agreesWithRules,
            String note,
            String disclosure) {}

    private final ModelInferenceService models;

    public NeuralInsightService(ModelInferenceService models) {
        this.models = models;
    }

    public ModelInfo info() {
        return models.info();
    }

    public NeuralView assess(PortfolioAnalytics a, PortfolioSnapshot s) {
        double[] risk = riskFeatures(a, s);
        double[] anomaly = anomalyFeatures(a, s);
        List<String> missing = new java.util.ArrayList<>();
        collectMissing(FeatureSpec.RISK, risk, missing);
        collectMissing(FeatureSpec.ANOMALY, anomaly, missing);

        boolean riskOk = models.riskModelAvailable();
        boolean anomalyOk = models.anomalyModelAvailable();
        Optional<RiskAssessment> r = a.empty() ? Optional.empty() : models.assessRisk(risk);
        Optional<AnomalyAssessment> an = a.empty() ? Optional.empty() : models.detectAnomaly(anomaly);
        String ruleClass = a.scores() == null ? null : a.scores().riskClass();
        Boolean agrees = r.isPresent() && ruleClass != null ? r.get().riskClass().equals(ruleClass) : null;
        String note = !riskOk ? "The neural risk model is unavailable; rule-based insights are shown without it."
                : a.empty() ? "No holdings to assess."
                : missing.isEmpty() ? null
                : "Some inputs were unavailable and replaced by training averages: " + String.join(", ", missing) + ".";
        return new NeuralView(riskOk, anomalyOk, r.orElse(null), an.orElse(null), named(FeatureSpec.RISK, risk),
                named(FeatureSpec.ANOMALY, anomaly), missing, ruleClass, agrees, note,
                "Educational model trained on synthetic data; not financial advice and not a validated risk rating.");
    }

    public static double[] riskFeatures(PortfolioAnalytics a, PortfolioSnapshot s) {
        return new double[] {
            nan(a.volatility()), nan(a.maxDrawdown()), nan(a.maxHoldingWeight()), nan(a.maxSectorWeight()),
            nan(a.averageCorrelation()), nan(a.hhi()), a.cashWeight(), nan(a.recentReturn()),
            s.tradesLast30Days(), activityScore(s)};
    }

    public static double[] anomalyFeatures(PortfolioAnalytics a, PortfolioSnapshot s) {
        double weighted = 0;
        boolean any = false;
        double invested = s.invested();
        for (Holding h : s.holdings()) {
            if (h.dailyChange() == null || invested <= 0) continue;
            weighted += h.dailyChange() * h.value() / invested;
            any = true;
        }
        double valueChange = Double.NaN;
        var av = s.accountValues();
        if (av != null && av.size() >= 2 && av.values()[av.size() - 2] > 0) {
            valueChange = av.values()[av.size() - 1] / av.values()[av.size() - 2] - 1;
        }
        double hhiChange = a.hhi() != null && s.previousHhi() != null ? a.hhi() - s.previousHhi() : Double.NaN;
        return new double[] {any ? weighted : Double.NaN, maxVolumeRatio(s), nan(a.volatility()), valueChange,
            s.tradesLast30Days(), hhiChange};
    }

    private static double maxVolumeRatio(PortfolioSnapshot s) {
        if (s.volumeRatios() == null || s.volumeRatios().isEmpty()) return Double.NaN;
        return s.volumeRatios().values().stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
    }

    private static double activityScore(PortfolioSnapshot s) {
        double ratio = maxVolumeRatio(s);
        return Double.isNaN(ratio) ? Double.NaN : Math.min(1.25, Math.max(0, (ratio - 1) / 2));
    }

    private static double nan(Double v) {
        return v == null ? Double.NaN : v;
    }

    private static void collectMissing(List<String> names, double[] values, List<String> out) {
        for (int i = 0; i < values.length; i++) {
            if (Double.isNaN(values[i]) && !out.contains(names.get(i))) out.add(names.get(i));
        }
    }

    private static Map<String, Double> named(List<String> names, double[] values) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i++) m.put(names.get(i), Double.isNaN(values[i]) ? null : values[i]);
        return m;
    }

    /** Maps the network's class to an insight severity: LOW and MODERATE raise nothing. */
    public static String severityFor(String riskClass) {
        return switch (riskClass) {
            case "VERY_HIGH" -> "CRITICAL";
            case "HIGH" -> "WARNING";
            default -> null;
        };
    }
}
