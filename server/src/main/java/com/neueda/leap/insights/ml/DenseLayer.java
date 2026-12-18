package com.neueda.leap.insights.ml;

import java.util.Arrays;

/** Immutable fully-connected layer. Weights are stored as [output][input]. */
public final class DenseLayer {
    private final double[][] weights;
    private final double[] biases;
    private final ActivationFunction activation;

    public DenseLayer(double[][] weights, double[] biases, ActivationFunction activation) {
        if (weights == null || weights.length == 0 || biases == null || biases.length != weights.length || activation == null)
            throw new IllegalArgumentException("Invalid layer dimensions or activation");
        int inputs = weights[0] == null ? 0 : weights[0].length;
        if (inputs == 0) throw new IllegalArgumentException("Layer needs at least one input");
        this.weights = new double[weights.length][inputs];
        for (int r = 0; r < weights.length; r++) {
            if (weights[r] == null || weights[r].length != inputs) throw new IllegalArgumentException("Ragged weights");
            this.weights[r] = weights[r].clone();
            for (double v : weights[r]) if (!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite weight");
        }
        this.biases = biases.clone();
        for (double v : biases) if (!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite bias");
        this.activation = activation;
    }

    public int inputSize() { return weights[0].length; }
    public int outputSize() { return weights.length; }
    public ActivationFunction activation() { return activation; }
    public double[][] weights() { return copy(weights); }
    public double[] biases() { return biases.clone(); }

    public double[] forward(double[] input) {
        if (input == null || input.length != inputSize()) throw new IllegalArgumentException("Expected " + inputSize() + " inputs");
        double[] z = new double[outputSize()];
        for (int o = 0; o < z.length; o++) {
            double sum = biases[o];
            for (int i = 0; i < input.length; i++) sum += weights[o][i] * input[i];
            z[o] = sum;
        }
        return activation.apply(z);
    }

    static double[][] copy(double[][] values) {
        return Arrays.stream(values).map(double[]::clone).toArray(double[][]::new);
    }
}
