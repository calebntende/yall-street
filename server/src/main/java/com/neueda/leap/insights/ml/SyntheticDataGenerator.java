package com.neueda.leap.insights.ml;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Seeded educational portfolio data; labels encode a weighted, nonlinear heuristic, not outcomes. */
public final class SyntheticDataGenerator {
    public record RiskSample(double[] features, int label) {
        public RiskSample { features = features.clone(); }
        @Override public double[] features() { return features.clone(); }
    }
    private SyntheticDataGenerator() {}

    public static List<RiskSample> generateRisk(int count, long seed) {
        if (count < 1) throw new IllegalArgumentException("count must be positive");
        Random r = new Random(seed); List<RiskSample> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double volatility = 0.015 + r.nextDouble() * 1.15;
            double drawdown = r.nextDouble() * 0.82;
            double holding = 0.04 + r.nextDouble() * 0.76;
            double sector = Math.min(1, holding + r.nextDouble() * (1 - holding));
            double correlation = -0.65 + r.nextDouble() * 1.55;
            double hhi = Math.min(1, 0.025 + r.nextDouble() * 0.72 + 0.12 * holding);
            double cash = r.nextDouble() * 0.72;
            double recentReturn = -0.48 + r.nextDouble() * 0.92;
            double trades = r.nextDouble() * 145;
            double unusual = r.nextDouble() * 1.25;
            double[] x = {volatility, drawdown, holding, sector, correlation, hhi, cash, recentReturn, trades, unusual};
            rows.add(new RiskSample(x, riskLabel(x)));
        }
        return List.copyOf(rows);
    }

    /** Four bands of an educational weighted score with concentration/downside interactions. */
    public static int riskLabel(double[] x) {
        if (x == null || x.length != 10) throw new IllegalArgumentException("Risk formula expects ten features");
        double vol = clamp(x[0] / 1.5, 0, 1), dd = clamp(x[1], 0, 1);
        double hold = clamp(x[2], 0, 1), sector = clamp(x[3], 0, 1), corr = clamp((x[4] + 1) / 2, 0, 1);
        double hhi = clamp(x[5], 0, 1), cash = clamp(x[6], 0, 1), downside = clamp(-x[7] * 2, 0, 1);
        double trading = clamp(x[8] / 145, 0, 1), unusual = clamp(x[9] / 1.25, 0, 1);
        double score = .19 * vol + .17 * dd + .10 * hold + .10 * sector + .13 * hhi + .08 * corr
                + .10 * (1 - cash) + .07 * downside + .04 * trading + .05 * unusual
                + .12 * vol * dd + .08 * hhi * sector + .06 * downside * unusual - .07 * cash * vol;
        if (score < .34) return 0;
        if (score < .49) return 1;
        if (score < .65) return 2;
        return 3;
    }

    /** Normal-only six-feature training/validation data, used for autoencoder fitting/calibration. */
    public static double[][] generateNormalAnomaly(int count, long seed) {
        if (count < 1) throw new IllegalArgumentException("count must be positive");
        Random r = new Random(seed); double[][] rows = new double[count][6];
        for (double[] x : rows) {
            x[0] = gaussian(r, 0, .025); x[1] = Math.max(.45, Math.min(1.8, gaussian(r, 1, .17)));
            x[2] = Math.max(.04, Math.min(.55, gaussian(r, .22, .08))); x[3] = gaussian(r, 0, .035);
            x[4] = Math.max(0, Math.min(30, gaussian(r, 8, 4))); x[5] = gaussian(r, 0, .035);
        }
        return rows;
    }
    private static double gaussian(Random r, double mean, double sd) { return mean + sd * r.nextGaussian(); }
    private static double clamp(double x, double lo, double hi) { return Math.max(lo, Math.min(hi, Double.isFinite(x) ? x : lo)); }
}
