package com.neueda.leap.insights.ml;

import java.util.Arrays;

/** Z-score scaling fitted exclusively to the supplied training rows; non-finite values use training means. */
public final class FeatureNormalizer {
    private final double[] means;
    private final double[] scales;
    private final double clamp;

    private FeatureNormalizer(double[] means, double[] scales, double clamp) {
        this.means = means.clone(); this.scales = scales.clone(); this.clamp = clamp;
    }

    public static FeatureNormalizer fit(double[][] trainingRows) { return fit(trainingRows, 8.0); }
    public static FeatureNormalizer fit(double[][] trainingRows, double clamp) {
        if (trainingRows == null || trainingRows.length == 0 || !Double.isFinite(clamp) || clamp <= 0) throw new IllegalArgumentException("Training rows and positive clamp required");
        int n = trainingRows[0].length;
        if (n == 0) throw new IllegalArgumentException("Rows cannot be empty");
        double[] means = new double[n], counts = new double[n];
        for (double[] row : trainingRows) {
            if (row == null || row.length != n) throw new IllegalArgumentException("Inconsistent feature dimensions");
            for (int j = 0; j < n; j++) if (Double.isFinite(row[j])) { means[j] += row[j]; counts[j]++; }
        }
        for (int j = 0; j < n; j++) means[j] = counts[j] == 0 ? 0 : means[j] / counts[j];
        double[] variances = new double[n];
        for (double[] row : trainingRows) for (int j = 0; j < n; j++) if (Double.isFinite(row[j])) variances[j] += Math.pow(row[j] - means[j], 2);
        double[] scales = new double[n];
        for (int j = 0; j < n; j++) { scales[j] = counts[j] == 0 ? 1 : Math.sqrt(variances[j] / counts[j]); if (!(scales[j] > 1e-12) || !Double.isFinite(scales[j])) scales[j] = 1; }
        return new FeatureNormalizer(means, scales, clamp);
    }

    public static FeatureNormalizer of(double[] means, double[] scales, double clamp) {
        if (means == null || scales == null || means.length == 0 || means.length != scales.length) throw new IllegalArgumentException("Invalid normalizer dimensions");
        double[] safeScales = scales.clone();
        for (int i = 0; i < safeScales.length; i++) if (!Double.isFinite(means[i]) || !Double.isFinite(safeScales[i]) || safeScales[i] <= 0) throw new IllegalArgumentException("Invalid normalizer parameter");
        if (!Double.isFinite(clamp) || clamp <= 0) throw new IllegalArgumentException("Invalid clamp");
        return new FeatureNormalizer(means, safeScales, clamp);
    }

    public double[] transform(double[] raw) {
        if (raw == null || raw.length != means.length) throw new IllegalArgumentException("Expected " + means.length + " features");
        double[] out = new double[raw.length];
        for (int i = 0; i < raw.length; i++) {
            double value = Double.isFinite(raw[i]) ? raw[i] : means[i];
            double z = (value - means[i]) / scales[i];
            out[i] = Math.max(-clamp, Math.min(clamp, Double.isFinite(z) ? z : 0));
        }
        return out;
    }
    public int size() { return means.length; }
    public double[] means() { return means.clone(); }
    public double[] scales() { return scales.clone(); }
    public double clamp() { return clamp; }
}
