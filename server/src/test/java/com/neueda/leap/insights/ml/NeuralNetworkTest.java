package com.neueda.leap.insights.ml;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class NeuralNetworkTest {
    @Test void activationsAndDimensionsAreStable() {
        double[] p = ActivationFunction.SOFTMAX.apply(new double[]{10000, 10001, 9999});
        assertEquals(1, Arrays.stream(p).sum(), 1e-12);
        assertTrue(Arrays.stream(p).allMatch(Double::isFinite));
        assertEquals(0, ActivationFunction.RELU.apply(-3));
        assertEquals(4, ActivationFunction.RELU.apply(4));
        DenseLayer layer = new DenseLayer(new double[][]{{1, 2}}, new double[]{0}, ActivationFunction.IDENTITY);
        assertArrayEquals(new double[]{5}, layer.forward(new double[]{1, 2}));
        assertThrows(IllegalArgumentException.class, () -> layer.forward(new double[]{1}));
        assertThrows(IllegalArgumentException.class, () -> new NeuralNetwork(List.of(layer, layer)));
    }

    @Test void forwardPassAndJsonRoundTripPreserveInference() {
        NeuralNetwork network = NeuralNetwork.random(new int[]{2, 3, 2}, new ActivationFunction[]{ActivationFunction.RELU, ActivationFunction.SOFTMAX}, 7);
        double[][] activations = network.forwardActivations(new double[]{.3, -.5});
        assertEquals(3, activations.length); assertEquals(2, activations[0].length); assertEquals(3, activations[1].length);
        NeuralNetwork copy = NeuralNetwork.fromJson(network.toJson());
        assertArrayEquals(network.predict(new double[]{.3, -.5}), copy.predict(new double[]{.3, -.5}), 0);
        assertThrows(IllegalArgumentException.class, () -> network.predict(new double[]{1}));
    }

    @Test void crossEntropyBackpropMatchesNumericalGradient() {
        NeuralNetwork n = NeuralNetwork.random(new int[]{2, 3, 2}, new ActivationFunction[]{ActivationFunction.SIGMOID, ActivationFunction.SOFTMAX}, 91);
        double[] x = {.4, -.7}, y = {1, 0};
        NetworkTrainer.Gradients g = NetworkTrainer.gradients(n, x, y, NetworkTrainer.Loss.CATEGORICAL_CROSS_ENTROPY);
        double eps = 1e-6;
        double[][][] w = n.layers().stream().map(DenseLayer::weights).toArray(double[][][]::new);
        double[][] b = n.layers().stream().map(DenseLayer::biases).toArray(double[][]::new);
        double original = w[1][0][1];
        w[1][0][1] = original + eps;
        double plus = NetworkTrainer.meanLoss(n.replaceParameters(w, b), new double[][]{x}, new double[][]{y}, NetworkTrainer.Loss.CATEGORICAL_CROSS_ENTROPY);
        w[1][0][1] = original - eps;
        double minus = NetworkTrainer.meanLoss(n.replaceParameters(w, b), new double[][]{x}, new double[][]{y}, NetworkTrainer.Loss.CATEGORICAL_CROSS_ENTROPY);
        assertEquals((plus - minus) / (2 * eps), g.weights()[1][0][1], 1e-6);
    }

    @Test void trainerUpdatesWeightsAndLearnsXor() {
        double[][] x = {{0,0},{0,1},{1,0},{1,1}}, y = {{0},{1},{1},{0}};
        NeuralNetwork n = NeuralNetwork.random(new int[]{2, 4, 1}, new ActivationFunction[]{ActivationFunction.SIGMOID, ActivationFunction.SIGMOID}, 19);
        double before = NetworkTrainer.meanLoss(n, x, y, NetworkTrainer.Loss.MEAN_SQUARED_ERROR);
        var fit = NetworkTrainer.train(n, x, y, NetworkTrainer.Loss.MEAN_SQUARED_ERROR, 5000, 4, .7, 33);
        assertTrue(fit.lossHistory().get(fit.lossHistory().size()-1) < before * .2);
        assertNotEquals(n.layers().get(0).weights()[0][0], fit.network().layers().get(0).weights()[0][0]);
        for (int i=0;i<4;i++) assertEquals(y[i][0] > .5, fit.network().predict(x[i])[0] > .5);
    }

    @Test void normalizerUsesTrainingStatisticsAndHandlesMissingAndExtremes() {
        FeatureNormalizer normalizer = FeatureNormalizer.fit(new double[][]{{1, 5},{3, 5}});
        assertArrayEquals(new double[]{0, 0}, normalizer.transform(new double[]{Double.NaN, Double.POSITIVE_INFINITY}));
        assertTrue(Arrays.stream(normalizer.transform(new double[]{Double.MAX_VALUE, -Double.MAX_VALUE})).allMatch(Double::isFinite));
        assertEquals(0, normalizer.means()[0] - 2, 0);
    }

    @Test void initializationAndSyntheticDataAreDeterministic() {
        var a = NeuralNetwork.random(new int[]{3,2}, new ActivationFunction[]{ActivationFunction.RELU}, 88);
        var b = NeuralNetwork.random(new int[]{3,2}, new ActivationFunction[]{ActivationFunction.RELU}, 88);
        assertEquals(a.toJson(), b.toJson());
        assertArrayEquals(SyntheticDataGenerator.generateRisk(10, 4).get(0).features(), SyntheticDataGenerator.generateRisk(10, 4).get(0).features());
    }

    @Test void splitIsDisjointDeterministicAndMetricsAreCorrect() {
        var rows = SyntheticDataGenerator.generateRisk(100, 8);
        var eval = new ModelEvaluationService(); var a = eval.split(rows, 10); var b = eval.split(rows, 10);
        assertEquals(a.train().size(), b.train().size()); assertEquals(a.train().get(0).label(), b.train().get(0).label());
        Set<SyntheticDataGenerator.RiskSample> ids = new HashSet<>(a.train());
        for (var item : a.validation()) assertTrue(ids.add(item));
        for (var item : a.test()) assertTrue(ids.add(item));
        assertEquals(rows.size(), ids.size());
        var m = eval.evaluate(new int[]{0,0,1,1}, new int[]{0,1,1,1}, 2);
        assertEquals(.75, m.accuracy()); assertEquals(.5, m.baselineAccuracy()); assertArrayEquals(new int[]{1,1}, m.confusionMatrix()[0]);
    }

    @Test void committedModelsBeatBaselineCoverAllClassesAndAreThreadSafe() throws Exception {
        ModelInferenceService service = new ModelInferenceService(new ModelStorageService());
        assertTrue(service.riskModelAvailable()); assertTrue(service.anomalyModelAvailable());
        assertThrows(IllegalArgumentException.class, () -> service.assessRisk(new double[9]));
        double[] extreme = {Double.MAX_VALUE, Double.NEGATIVE_INFINITY, Double.NaN, 1, 0, .5, Double.POSITIVE_INFINITY, -Double.MAX_VALUE, 100000, 1e200};
        assertTrue(Arrays.stream(service.assessRisk(extreme).orElseThrow().classScores()).allMatch(Double::isFinite));
        var rows = SyntheticDataGenerator.generateRisk(6000, service.info().seed());
        var split = new ModelEvaluationService().split(rows, service.info().seed() ^ 0x5EEDL);
        int correct=0; Set<String> predictions=new HashSet<>();
        for (var r : split.test()) { var result=service.assessRisk(r.features()).orElseThrow(); if (r.label()==Arrays.asList("LOW","MODERATE","HIGH","VERY_HIGH").indexOf(result.riskClass())) correct++; predictions.add(result.riskClass()); }
        double acc=(double)correct/split.test().size();
        assertTrue(acc > service.info().baselineAccuracy() + .12, "test accuracy="+acc+", baseline="+service.info().baselineAccuracy());
        assertEquals(Set.of("LOW","MODERATE","HIGH","VERY_HIGH"), predictions);
        double[] input=rows.get(0).features(); var expected=service.assessRisk(input).orElseThrow().classScores();
        try (var pool=Executors.newFixedThreadPool(8)) {
            var tasks=java.util.stream.IntStream.range(0,80).<java.util.concurrent.Callable<double[]>>mapToObj(i -> () -> service.assessRisk(input).orElseThrow().classScores()).toList();
            for (var future:pool.invokeAll(tasks)) assertArrayEquals(expected, future.get(), 0);
        }
    }

    @Test void anomalyThresholdIsCalibratedAndOutlierHasHigherError() {
        ModelInferenceService service = new ModelInferenceService(new ModelStorageService());
        assertTrue(service.anomalyModelAvailable());
        var normal=service.detectAnomaly(new double[]{0,1,.22,0,8,0}).orElseThrow();
        var outlier=service.detectAnomaly(new double[]{.8,8,2,-.8,100,.9}).orElseThrow();
        assertTrue(normal.threshold() > 0); assertEquals(normal.reconstructionError()/normal.threshold(), normal.anomalyScore(), 1e-12);
        assertTrue(outlier.reconstructionError() > normal.reconstructionError());
        assertTrue(Double.isFinite(outlier.anomalyScore()));
    }

    @Test void missingModelsStayUnavailableWithoutFabricatingResults() throws Exception {
        Path empty=Files.createTempDirectory(Path.of("src/test/java/com/neueda/leap/insights/ml"), "missing-models-");
        try {
            ModelInferenceService service = new ModelInferenceService(new ModelStorageService(empty));
            assertFalse(service.riskModelAvailable()); assertFalse(service.anomalyModelAvailable());
            assertTrue(service.assessRisk(new double[10]).isEmpty()); assertTrue(service.detectAnomaly(new double[6]).isEmpty());
            assertFalse(service.info().riskAvailable());
        } finally { try (var files=Files.list(empty)) { files.forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} }); } Files.deleteIfExists(empty); }
    }
}
