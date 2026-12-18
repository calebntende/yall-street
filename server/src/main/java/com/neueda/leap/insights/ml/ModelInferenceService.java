package com.neueda.leap.insights.ml;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Loads committed models once at startup; inference is immutable and never trains at runtime. */
@Service
public class ModelInferenceService {
    private static final String[] CLASSES = {"LOW", "MODERATE", "HIGH", "VERY_HIGH"};
    private final ModelStorageService storage;
    private final ModelStorageService.ModelArtifact risk;
    private final ModelStorageService.ModelArtifact anomaly;
    private final ModelInfo metadata;

    @Autowired
    public ModelInferenceService(ModelStorageService storage) {
        this.storage = storage;
        ModelStorageService.ModelArtifact r = null, a = null; ModelInfo m = null;
        try { r = storage.loadRisk(); if (r.network().inputSize() != 10 || r.network().outputSize() != 4 || r.normalizer().size() != 10) r = null; }
        catch (IOException | RuntimeException ignored) { r = null; }
        try { a = storage.loadAnomaly(); if (a.network().inputSize() != 6 || a.network().outputSize() != 6 || a.normalizer().size() != 6 || !(a.threshold() > 0) || !Double.isFinite(a.threshold())) a = null; }
        catch (IOException | RuntimeException ignored) { a = null; }
        try { m = storage.loadMetadata(); } catch (IOException | RuntimeException ignored) { m = null; }
        this.risk = r; this.anomaly = a; this.metadata = m;
    }

    public boolean riskModelAvailable() { return risk != null; }
    public boolean anomalyModelAvailable() { return anomaly != null; }

    public Optional<RiskAssessment> assessRisk(double[] rawFeatures10) {
        if (risk == null) return Optional.empty();
        double[] normalized = risk.normalizer().transform(rawFeatures10);
        double[][] activations = risk.network().forwardActivations(normalized);
        double[] scores = activations[activations.length - 1];
        int best = ModelTrainingCli.argmax(scores);
        Map<String, Double> sensitivity = new LinkedHashMap<>();
        for (int i = 0; i < normalized.length; i++) {
            double[] moved = normalized.clone(); moved[i] = Math.min(8.0, moved[i] + 1.0);
            double change = risk.network().predict(moved)[best] - scores[best];
            sensitivity.put(FeatureSpec.RISK.get(i), change);
        }
        return Optional.of(new RiskAssessment(CLASSES[best], scores, CLASSES, normalized, activations, sensitivity, risk.version(), Instant.now()));
    }

    public Optional<AnomalyAssessment> detectAnomaly(double[] rawFeatures6) {
        if (anomaly == null) return Optional.empty();
        double[] normalized = anomaly.normalizer().transform(rawFeatures6);
        double[] reconstruction = anomaly.network().predict(normalized);
        double error = 0;
        for (int i = 0; i < normalized.length; i++) error += Math.pow(reconstruction[i] - normalized[i], 2);
        error /= normalized.length;
        double score = error / anomaly.threshold();
        return Optional.of(new AnomalyAssessment(error, anomaly.threshold(), score, error > anomaly.threshold(), anomaly.version(), Instant.now()));
    }

    public ModelInfo info() {
        if (metadata != null) return new ModelInfo(risk != null, anomaly != null, risk == null ? "unavailable" : risk.version(), anomaly == null ? "unavailable" : anomaly.version(),
                metadata.trainedAt(), metadata.seed(), risk == null ? new int[0] : risk.network().architecture(), anomaly == null ? new int[0] : anomaly.network().architecture(),
                metadata.trainSize(), metadata.validationSize(), metadata.testSize(), metadata.testAccuracy(), metadata.baselineAccuracy(), metadata.confusionMatrix(),
                metadata.riskFeatureNames(), metadata.anomalyFeatureNames(), metadata.trainingDataDisclosure(), metadata.limitations());
        return new ModelInfo(risk != null, anomaly != null, risk == null ? "unavailable" : risk.version(), anomaly == null ? "unavailable" : anomaly.version(),
                null, 0, risk == null ? new int[0] : risk.network().architecture(), anomaly == null ? new int[0] : anomaly.network().architecture(),
                0, 0, 0, 0, 0, new int[0][0], FeatureSpec.RISK, FeatureSpec.ANOMALY,
                ModelTrainingCli.DISCLOSURE, ModelTrainingCli.LIMITATIONS);
    }
}
