package com.neueda.leap.insights.ml;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Immutable network suitable for concurrent inference. */
public final class NeuralNetwork {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<DenseLayer> layers;
    private final int inputSize;

    public NeuralNetwork(List<DenseLayer> layers) {
        if (layers == null || layers.isEmpty()) throw new IllegalArgumentException("Network needs layers");
        List<DenseLayer> copy = List.copyOf(layers);
        for (int i = 1; i < copy.size(); i++) if (copy.get(i - 1).outputSize() != copy.get(i).inputSize())
            throw new IllegalArgumentException("Adjacent layer dimensions do not match");
        this.layers = copy;
        this.inputSize = copy.get(0).inputSize();
    }

    public static NeuralNetwork random(int[] architecture, ActivationFunction[] activations, long seed) {
        if (architecture == null || activations == null || architecture.length < 2 || activations.length != architecture.length - 1)
            throw new IllegalArgumentException("Architecture/activation mismatch");
        java.util.Random random = new java.util.Random(seed);
        List<DenseLayer> layers = new ArrayList<>();
        for (int l = 0; l < activations.length; l++) {
            int in = architecture[l], out = architecture[l + 1];
            if (in < 1 || out < 1) throw new IllegalArgumentException("Layer sizes must be positive");
            double[][] w = new double[out][in];
            double limit = Math.sqrt(6.0 / (in + out));
            for (int o = 0; o < out; o++) for (int i = 0; i < in; i++) w[o][i] = (random.nextDouble() * 2 - 1) * limit;
            layers.add(new DenseLayer(w, new double[out], activations[l]));
        }
        return new NeuralNetwork(layers);
    }

    public int inputSize() { return inputSize; }
    public int outputSize() { return layers.get(layers.size() - 1).outputSize(); }
    public int[] architecture() {
        int[] a = new int[layers.size() + 1]; a[0] = inputSize;
        for (int i = 0; i < layers.size(); i++) a[i + 1] = layers.get(i).outputSize();
        return a;
    }
    public List<DenseLayer> layers() { return layers; }
    public double[][] forwardActivations(double[] input) {
        if (input == null || input.length != inputSize) throw new IllegalArgumentException("Expected " + inputSize + " inputs");
        double[][] all = new double[layers.size() + 1][];
        all[0] = input.clone();
        for (int i = 0; i < layers.size(); i++) all[i + 1] = layers.get(i).forward(all[i]);
        return all;
    }
    public double[] predict(double[] input) { double[][] a = forwardActivations(input); return a[a.length - 1].clone(); }

    NeuralNetwork replaceParameters(double[][][] weights, double[][] biases) {
        List<DenseLayer> replaced = new ArrayList<>();
        for (int i = 0; i < layers.size(); i++) replaced.add(new DenseLayer(weights[i], biases[i], layers.get(i).activation()));
        return new NeuralNetwork(replaced);
    }

    public String toJson() {
        ObjectNode root = JSON.createObjectNode(); root.put("formatVersion", 1);
        ArrayNode ls = root.putArray("layers");
        for (DenseLayer layer : layers) {
            ObjectNode node = ls.addObject(); node.put("activation", layer.activation().name());
            ArrayNode ws = node.putArray("weights");
            for (double[] row : layer.weights()) { ArrayNode r = ws.addArray(); for (double v : row) r.add(v); }
            ArrayNode bs = node.putArray("biases"); for (double v : layer.biases()) bs.add(v);
        }
        try { return JSON.writeValueAsString(root); } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public static NeuralNetwork fromJson(String json) {
        try {
            JsonNode root = JSON.readTree(json);
            if (root.path("formatVersion").asInt(-1) != 1 || !root.path("layers").isArray()) throw new IllegalArgumentException("Unsupported network JSON");
            List<DenseLayer> layers = new ArrayList<>();
            for (JsonNode node : root.path("layers")) {
                JsonNode rows = node.path("weights"), bs = node.path("biases");
                double[][] w = new double[rows.size()][];
                for (int r = 0; r < rows.size(); r++) { w[r] = new double[rows.get(r).size()]; for (int c = 0; c < w[r].length; c++) w[r][c] = rows.get(r).get(c).asDouble(); }
                double[] b = new double[bs.size()]; for (int i = 0; i < b.length; i++) b[i] = bs.get(i).asDouble();
                layers.add(new DenseLayer(w, b, ActivationFunction.valueOf(node.path("activation").asText())));
            }
            return new NeuralNetwork(layers);
        } catch (IOException | RuntimeException e) { throw new IllegalArgumentException("Invalid network JSON", e); }
    }
}
