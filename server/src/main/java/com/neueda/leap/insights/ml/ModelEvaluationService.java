package com.neueda.leap.insights.ml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Metrics and deterministic, class-stratified data splitting. */
public final class ModelEvaluationService {
    public record DatasetSplit(List<SyntheticDataGenerator.RiskSample> train, List<SyntheticDataGenerator.RiskSample> validation, List<SyntheticDataGenerator.RiskSample> test) {
        public DatasetSplit { train = List.copyOf(train); validation = List.copyOf(validation); test = List.copyOf(test); }
    }
    public record Metrics(double accuracy, double baselineAccuracy, int[][] confusionMatrix, double[] precision, double[] recall, double[] f1) {
        public Metrics { confusionMatrix = copy(confusionMatrix); precision = precision.clone(); recall = recall.clone(); f1 = f1.clone(); }
        @Override public int[][] confusionMatrix() { return copy(confusionMatrix); }
        @Override public double[] precision() { return precision.clone(); }
        @Override public double[] recall() { return recall.clone(); }
        @Override public double[] f1() { return f1.clone(); }
    }
    public DatasetSplit split(List<SyntheticDataGenerator.RiskSample> rows, long seed) { return split(rows, seed, .7, .15); }
    public DatasetSplit split(List<SyntheticDataGenerator.RiskSample> rows, long seed, double trainFraction, double validationFraction) {
        if (rows == null || rows.size() < 3 || trainFraction <= 0 || validationFraction <= 0 || trainFraction + validationFraction >= 1) throw new IllegalArgumentException("Invalid split proportions/data");
        List<List<SyntheticDataGenerator.RiskSample>> byClass = new ArrayList<>(); for (int i = 0; i < 4; i++) byClass.add(new ArrayList<>());
        for (var row : rows) { if (row.label() < 0 || row.label() > 3) throw new IllegalArgumentException("Class must be 0..3"); byClass.get(row.label()).add(row); }
        Random random = new Random(seed); List<SyntheticDataGenerator.RiskSample> train = new ArrayList<>(), val = new ArrayList<>(), test = new ArrayList<>();
        for (var group : byClass) {
            Collections.shuffle(group, random); int nTrain = (int) Math.floor(group.size() * trainFraction), nVal = (int) Math.floor(group.size() * validationFraction);
            train.addAll(group.subList(0, nTrain)); val.addAll(group.subList(nTrain, nTrain + nVal)); test.addAll(group.subList(nTrain + nVal, group.size()));
        }
        Collections.shuffle(train, random); Collections.shuffle(val, random); Collections.shuffle(test, random);
        return new DatasetSplit(train, val, test);
    }

    public Metrics evaluate(int[] actual, int[] predicted, int classes) {
        if (actual == null || predicted == null || actual.length == 0 || actual.length != predicted.length || classes < 2) throw new IllegalArgumentException("Invalid metric inputs");
        int[][] cm = new int[classes][classes]; int[] support = new int[classes];
        for (int i = 0; i < actual.length; i++) { if (actual[i] < 0 || actual[i] >= classes || predicted[i] < 0 || predicted[i] >= classes) throw new IllegalArgumentException("Class out of range"); cm[actual[i]][predicted[i]]++; support[actual[i]]++; }
        int correct = 0, majority = 0, total = actual.length; for (int i = 0; i < classes; i++) { correct += cm[i][i]; majority = Math.max(majority, support[i]); }
        double[] p = new double[classes], r = new double[classes], f = new double[classes];
        for (int c = 0; c < classes; c++) { int predictedCount = 0; for (int i = 0; i < classes; i++) predictedCount += cm[i][c]; p[c] = predictedCount == 0 ? 0 : (double) cm[c][c] / predictedCount; r[c] = support[c] == 0 ? 0 : (double) cm[c][c] / support[c]; f[c] = p[c] + r[c] == 0 ? 0 : 2 * p[c] * r[c] / (p[c] + r[c]); }
        return new Metrics((double) correct / total, (double) majority / total, cm, p, r, f);
    }
    private static int[][] copy(int[][] a) { return java.util.Arrays.stream(a).map(int[]::clone).toArray(int[][]::new); }
}
