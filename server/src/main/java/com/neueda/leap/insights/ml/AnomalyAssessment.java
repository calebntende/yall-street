package com.neueda.leap.insights.ml;

import java.time.Instant;

public record AnomalyAssessment(double reconstructionError, double threshold, double anomalyScore, boolean anomalous, String modelVersion, Instant inferredAt) {}
