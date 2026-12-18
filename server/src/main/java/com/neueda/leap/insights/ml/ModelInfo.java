package com.neueda.leap.insights.ml;

import java.time.Instant;
import java.util.List;

public record ModelInfo(boolean riskAvailable, boolean anomalyAvailable, String riskModelVersion, String anomalyModelVersion,
                        Instant trainedAt, long seed, int[] riskArchitecture, int[] anomalyArchitecture,
                        int trainSize, int validationSize, int testSize, double testAccuracy, double baselineAccuracy,
                        int[][] confusionMatrix, List<String> riskFeatureNames, List<String> anomalyFeatureNames,
                        String trainingDataDisclosure, String limitations) {
    public ModelInfo {
        riskArchitecture = riskArchitecture.clone(); anomalyArchitecture = anomalyArchitecture.clone();
        confusionMatrix = java.util.Arrays.stream(confusionMatrix).map(int[]::clone).toArray(int[][]::new);
        riskFeatureNames = List.copyOf(riskFeatureNames); anomalyFeatureNames = List.copyOf(anomalyFeatureNames);
    }
    @Override public int[] riskArchitecture() { return riskArchitecture.clone(); }
    @Override public int[] anomalyArchitecture() { return anomalyArchitecture.clone(); }
    @Override public int[][] confusionMatrix() { return java.util.Arrays.stream(confusionMatrix).map(int[]::clone).toArray(int[][]::new); }
}
