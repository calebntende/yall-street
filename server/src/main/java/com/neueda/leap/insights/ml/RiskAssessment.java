package com.neueda.leap.insights.ml;

import java.time.Instant;
import java.util.Map;

public record RiskAssessment(String riskClass, double[] classScores, String[] classLabels, double[] normalizedInputs,
                             double[][] layerActivations, Map<String, Double> featureSensitivity, String modelVersion, Instant inferredAt) {
    public RiskAssessment { classScores = classScores.clone(); classLabels = classLabels.clone(); normalizedInputs = normalizedInputs.clone(); layerActivations = DenseLayer.copy(layerActivations); featureSensitivity = Map.copyOf(featureSensitivity); }
    @Override public double[] classScores() { return classScores.clone(); }
    @Override public String[] classLabels() { return classLabels.clone(); }
    @Override public double[] normalizedInputs() { return normalizedInputs.clone(); }
    @Override public double[][] layerActivations() { return DenseLayer.copy(layerActivations); }
}
