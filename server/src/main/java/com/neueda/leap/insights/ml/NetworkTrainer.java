package com.neueda.leap.insights.ml;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Deterministic mini-batch SGD with explicit cross-entropy and mean-squared-error objectives. */
public final class NetworkTrainer {
    public enum Loss { CATEGORICAL_CROSS_ENTROPY, MEAN_SQUARED_ERROR }
    public record TrainingResult(NeuralNetwork network, List<Double> lossHistory) { public TrainingResult { lossHistory = List.copyOf(lossHistory); } }
    public record Gradients(double[][][] weights, double[][] biases, double loss) {}
    private NetworkTrainer() {}

    public static double crossEntropy(double[] probabilities, double[] target) {
        if (probabilities.length == 0 || probabilities.length != target.length) throw new IllegalArgumentException("Target size mismatch");
        double loss = 0;
        for (int i = 0; i < target.length; i++) {
            if (target[i] < 0 || !Double.isFinite(target[i])) throw new IllegalArgumentException("Invalid target");
            loss -= target[i] * Math.log(Math.max(1e-15, probabilities[i]));
        }
        return loss;
    }

    public static Gradients gradients(NeuralNetwork network, double[] input, double[] target, Loss loss) {
        if (network == null || input == null || target == null || loss == null || input.length != network.inputSize() || target.length != network.outputSize()) throw new IllegalArgumentException("Input/target dimensions do not match network");
        int n = network.layers().size();
        double[][] activations = new double[n + 1][];
        double[][] zs = new double[n][];
        activations[0] = input.clone();
        for (int l = 0; l < n; l++) {
            DenseLayer layer = network.layers().get(l); double[][] w = layer.weights(); double[] b = layer.biases();
            zs[l] = new double[layer.outputSize()];
            for (int o = 0; o < zs[l].length; o++) { zs[l][o] = b[o]; for (int i = 0; i < activations[l].length; i++) zs[l][o] += w[o][i] * activations[l][i]; }
            activations[l + 1] = layer.activation().apply(zs[l]);
        }
        double[] output = activations[n];
        double objective;
        double[] delta = new double[output.length];
        if (loss == Loss.CATEGORICAL_CROSS_ENTROPY) {
            if (network.layers().get(n - 1).activation() != ActivationFunction.SOFTMAX) throw new IllegalArgumentException("Cross-entropy requires softmax output");
            objective = crossEntropy(output, target);
            for (int j = 0; j < delta.length; j++) delta[j] = output[j] - target[j];
        } else {
            objective = 0;
            for (int j = 0; j < output.length; j++) { objective += Math.pow(output[j] - target[j], 2) / output.length; delta[j] = 2 * (output[j] - target[j]) / output.length; }
            ActivationFunction af = network.layers().get(n - 1).activation();
            if (af == ActivationFunction.SOFTMAX) throw new IllegalArgumentException("MSE does not support softmax output");
            for (int j = 0; j < delta.length; j++) delta[j] *= af.derivativeFromPreActivation(zs[n - 1][j]);
        }
        double[][][] gw = new double[n][][]; double[][] gb = new double[n][];
        for (int l = n - 1; l >= 0; l--) {
            DenseLayer layer = network.layers().get(l); double[][] w = layer.weights();
            gw[l] = new double[layer.outputSize()][layer.inputSize()]; gb[l] = delta.clone();
            for (int o = 0; o < delta.length; o++) for (int i = 0; i < activations[l].length; i++) gw[l][o][i] = delta[o] * activations[l][i];
            if (l > 0) {
                double[] previous = new double[layer.inputSize()];
                ActivationFunction prevActivation = network.layers().get(l - 1).activation();
                for (int i = 0; i < previous.length; i++) {
                    for (int o = 0; o < delta.length; o++) previous[i] += w[o][i] * delta[o];
                    previous[i] *= prevActivation.derivativeFromPreActivation(zs[l - 1][i]);
                }
                delta = previous;
            }
        }
        return new Gradients(gw, gb, objective);
    }

    public static TrainingResult train(NeuralNetwork initial, double[][] inputs, double[][] targets, Loss loss,
                                       int epochs, int batchSize, double learningRate, long seed) {
        if (inputs == null || targets == null || inputs.length == 0 || inputs.length != targets.length || epochs < 1 || batchSize < 1 || !(learningRate > 0)) throw new IllegalArgumentException("Invalid training arguments");
        for (int i = 0; i < inputs.length; i++) if (inputs[i].length != initial.inputSize() || targets[i].length != initial.outputSize()) throw new IllegalArgumentException("Training dimensions do not match network");
        int layers = initial.layers().size();
        double[][][] w = new double[layers][][]; double[][] b = new double[layers][];
        for (int l = 0; l < layers; l++) { w[l] = initial.layers().get(l).weights(); b[l] = initial.layers().get(l).biases(); }
        int[] order = new int[inputs.length]; for (int i = 0; i < order.length; i++) order[i] = i;
        Random random = new Random(seed); List<Double> history = new ArrayList<>();
        for (int epoch = 0; epoch < epochs; epoch++) {
            for (int i = order.length - 1; i > 0; i--) { int j = random.nextInt(i + 1); int t = order[i]; order[i] = order[j]; order[j] = t; }
            for (int start = 0; start < order.length; start += batchSize) {
                int size = Math.min(batchSize, order.length - start);
                double[][][] sumW = new double[layers][][]; double[][] sumB = new double[layers][];
                for (int l = 0; l < layers; l++) { sumW[l] = new double[w[l].length][w[l][0].length]; sumB[l] = new double[b[l].length]; }
                NeuralNetwork current = initial.replaceParameters(w, b);
                for (int k = start; k < start + size; k++) {
                    Gradients g = gradients(current, inputs[order[k]], targets[order[k]], loss);
                    for (int l = 0; l < layers; l++) {
                        for (int o = 0; o < sumB[l].length; o++) { sumB[l][o] += g.biases[l][o]; for (int i = 0; i < sumW[l][o].length; i++) sumW[l][o][i] += g.weights[l][o][i]; }
                    }
                }
                for (int l = 0; l < layers; l++) for (int o = 0; o < b[l].length; o++) {
                    b[l][o] -= learningRate * sumB[l][o] / size;
                    for (int i = 0; i < w[l][o].length; i++) w[l][o][i] -= learningRate * sumW[l][o][i] / size;
                }
            }
            NeuralNetwork trained = initial.replaceParameters(w, b);
            history.add(meanLoss(trained, inputs, targets, loss));
        }
        return new TrainingResult(initial.replaceParameters(w, b), history);
    }

    public static double meanLoss(NeuralNetwork network, double[][] inputs, double[][] targets, Loss loss) {
        double sum = 0; for (int i = 0; i < inputs.length; i++) sum += gradients(network, inputs[i], targets[i], loss).loss(); return sum / inputs.length;
    }
}
