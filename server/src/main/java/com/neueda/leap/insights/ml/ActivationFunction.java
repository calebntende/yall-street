package com.neueda.leap.insights.ml;

import java.util.Arrays;

/** Activations used by the small feed-forward networks. */
public enum ActivationFunction {
    RELU, SIGMOID, IDENTITY, SOFTMAX;

    public double apply(double value) {
        return switch (this) {
            case RELU -> Math.max(0.0, value);
            case SIGMOID -> value >= 0 ? 1.0 / (1.0 + Math.exp(-value)) : Math.exp(value) / (1.0 + Math.exp(value));
            case IDENTITY -> value;
            case SOFTMAX -> throw new IllegalStateException("Softmax is a vector activation");
        };
    }

    public double derivativeFromPreActivation(double value) {
        return switch (this) {
            case RELU -> value > 0 ? 1.0 : 0.0;
            case SIGMOID -> { double s = apply(value); yield s * (1.0 - s); }
            case IDENTITY -> 1.0;
            case SOFTMAX -> throw new IllegalStateException("Use the softmax/cross-entropy gradient");
        };
    }

    public double[] apply(double[] values) {
        if (this != SOFTMAX) return Arrays.stream(values).map(this::apply).toArray();
        if (values.length == 0) throw new IllegalArgumentException("Softmax needs at least one value");
        double max = Arrays.stream(values).filter(Double::isFinite).max().orElse(0.0);
        double[] result = new double[values.length];
        double sum = 0;
        for (int i = 0; i < values.length; i++) {
            double e = Math.exp(Math.max(-745.0, Math.min(709.0, values[i] - max)));
            result[i] = Double.isFinite(e) ? e : 0.0;
            sum += result[i];
        }
        if (!(sum > 0) || !Double.isFinite(sum)) {
            Arrays.fill(result, 1.0 / result.length);
        } else {
            for (int i = 0; i < result.length; i++) result[i] /= sum;
        }
        return result;
    }
}
