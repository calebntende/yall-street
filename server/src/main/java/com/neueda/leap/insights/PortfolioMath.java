package com.neueda.leap.insights;

import java.util.OptionalDouble;

/**
 * Pure statistical helpers. Every method returns an empty result (never NaN, Infinity or a made-up value) when the
 * input is too short, has zero variance, or would divide by zero.
 */
public final class PortfolioMath {

    private PortfolioMath() {}

    public static OptionalDouble mean(double[] x) {
        if (x == null || x.length == 0) return OptionalDouble.empty();
        double sum = 0;
        for (double v : x) sum += v;
        return OptionalDouble.of(sum / x.length);
    }

    /** Sample standard deviation (n - 1). Needs at least two observations. */
    public static OptionalDouble stdDev(double[] x) {
        if (x == null || x.length < 2) return OptionalDouble.empty();
        double m = mean(x).getAsDouble();
        double ss = 0;
        for (double v : x) ss += (v - m) * (v - m);
        return OptionalDouble.of(Math.sqrt(ss / (x.length - 1)));
    }

    /** Simple period returns from a price series; a non-positive previous price makes the whole series unusable. */
    public static double[] simpleReturns(double[] prices) {
        if (prices == null || prices.length < 2) return new double[0];
        double[] out = new double[prices.length - 1];
        for (int i = 1; i < prices.length; i++) {
            if (!(prices[i - 1] > 0) || !Double.isFinite(prices[i])) return new double[0];
            out[i - 1] = prices[i] / prices[i - 1] - 1;
        }
        return out;
    }

    public static OptionalDouble annualizedVolatility(double[] returns, int periodsPerYear, int minObservations) {
        if (returns == null || returns.length < Math.max(2, minObservations)) return OptionalDouble.empty();
        OptionalDouble sd = stdDev(returns);
        return sd.isPresent() ? OptionalDouble.of(sd.getAsDouble() * Math.sqrt(periodsPerYear)) : sd;
    }

    /** Largest peak-to-trough fall of the compounded return series, as a positive fraction (0.2 = -20%). */
    public static OptionalDouble maxDrawdown(double[] returns, int minObservations) {
        if (returns == null || returns.length < Math.max(2, minObservations)) return OptionalDouble.empty();
        double level = 1, peak = 1, worst = 0;
        for (double r : returns) {
            level *= 1 + r;
            peak = Math.max(peak, level);
            worst = Math.max(worst, (peak - level) / peak);
        }
        return OptionalDouble.of(worst);
    }

    /** (annualized mean excess return) / (annualized volatility). Empty for zero-variance series. */
    public static OptionalDouble sharpe(double[] returns, double annualRiskFree, int periodsPerYear, int minObservations) {
        if (returns == null || returns.length < Math.max(2, minObservations)) return OptionalDouble.empty();
        double sd = stdDev(returns).getAsDouble();
        if (sd < 1e-12) return OptionalDouble.empty();
        double meanExcess = mean(returns).getAsDouble() - annualRiskFree / periodsPerYear;
        return OptionalDouble.of(meanExcess * periodsPerYear / (sd * Math.sqrt(periodsPerYear)));
    }

    /** Pearson correlation of two equally long series; empty when either has zero variance or n &lt; 3. */
    public static OptionalDouble pearson(double[] a, double[] b) {
        if (a == null || b == null || a.length != b.length || a.length < 3) return OptionalDouble.empty();
        double ma = mean(a).getAsDouble(), mb = mean(b).getAsDouble();
        double sab = 0, saa = 0, sbb = 0;
        for (int i = 0; i < a.length; i++) {
            double da = a[i] - ma, db = b[i] - mb;
            sab += da * db;
            saa += da * da;
            sbb += db * db;
        }
        if (saa < 1e-18 || sbb < 1e-18) return OptionalDouble.empty();
        return OptionalDouble.of(Math.max(-1, Math.min(1, sab / Math.sqrt(saa * sbb))));
    }

    /** Herfindahl-Hirschman index of weights that sum to one: 1/n for equal weights, 1 for a single holding. */
    public static OptionalDouble hhi(double[] weights) {
        if (weights == null || weights.length == 0) return OptionalDouble.empty();
        double total = 0;
        for (double w : weights) total += Math.max(0, w);
        if (total <= 0) return OptionalDouble.empty();
        double sum = 0;
        for (double w : weights) {
            double share = Math.max(0, w) / total;
            sum += share * share;
        }
        return OptionalDouble.of(sum);
    }

    /**
     * Time-weighted return across sub-periods so deposits and withdrawals are not counted as investment gains.
     * {@code values[i]} is the account value at the end of period i, and {@code flows[i]} is the net external cash flow
     * received at the end of period i (positive = deposit), assumed to happen after the end-of-period valuation is
     * struck, so period i's growth is values[i] / (values[i-1] + flows[i-1]) - 1.
     */
    public static OptionalDouble timeWeightedReturn(double[] values, double[] flows) {
        if (values == null || values.length < 2) return OptionalDouble.empty();
        double growth = 1;
        for (int i = 1; i < values.length; i++) {
            double base = values[i - 1] + (flows == null || i - 1 >= flows.length ? 0 : flows[i - 1]);
            if (!(base > 0) || !Double.isFinite(values[i])) return OptionalDouble.empty();
            growth *= values[i] / base;
        }
        return OptionalDouble.of(growth - 1);
    }

    /** Time-weighted return series (one return per period) using the same flow convention as above. */
    public static double[] timeWeightedReturnSeries(double[] values, double[] flows) {
        if (values == null || values.length < 2) return new double[0];
        double[] out = new double[values.length - 1];
        for (int i = 1; i < values.length; i++) {
            double base = values[i - 1] + (flows == null || i - 1 >= flows.length ? 0 : flows[i - 1]);
            if (!(base > 0) || !Double.isFinite(values[i])) return new double[0];
            out[i - 1] = values[i] / base - 1;
        }
        return out;
    }
}
