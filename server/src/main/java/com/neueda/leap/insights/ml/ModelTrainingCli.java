package com.neueda.leap.insights.ml;

import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/** Development-time trainer. Never invoked by application startup. Args: [seed] [output-directory] [risk-epochs]. */
public final class ModelTrainingCli {
    public static final String DISCLOSURE = "Educational synthetic labels come from a weighted-score formula over volatility, drawdown, concentration, correlation, low cash, downside, trading activity, and nonlinear interactions mapped to four risk bands; they are not verified financial outcomes.";
    public static final String LIMITATIONS = "Synthetic training data and a heuristic label rule are not calibrated to market outcomes, do not capture all portfolio context, and are not financial advice. Validate independently before any use.";
    private static final String RISK_VERSION = "portfolio-risk-v1", ANOMALY_VERSION = "anomaly-v1";
    private ModelTrainingCli() {}

    public static void main(String[] args) throws Exception {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 20261207L;
        Path output = args.length > 1 ? Path.of(args[1]) : defaultOutput();
        int riskEpochs = args.length > 2 ? Integer.parseInt(args[2]) : 100;
        ModelEvaluationService evaluation = new ModelEvaluationService();
        List<SyntheticDataGenerator.RiskSample> all = SyntheticDataGenerator.generateRisk(6000, seed);
        ModelEvaluationService.DatasetSplit split = evaluation.split(all, seed ^ 0x5EEDL);
        double[][] trainRaw = split.train().stream().map(SyntheticDataGenerator.RiskSample::features).toArray(double[][]::new);
        FeatureNormalizer riskNorm = FeatureNormalizer.fit(trainRaw);
        double[][] xTrain = transform(split.train(), riskNorm), yTrain = oneHot(split.train());
        NeuralNetwork risk = NeuralNetwork.random(new int[]{10,16,8,4}, new ActivationFunction[]{ActivationFunction.RELU,ActivationFunction.RELU,ActivationFunction.SOFTMAX}, seed);
        NetworkTrainer.TrainingResult riskFit = NetworkTrainer.train(risk, xTrain, yTrain, NetworkTrainer.Loss.CATEGORICAL_CROSS_ENTROPY, riskEpochs, 32, .025, seed ^ 11);
        int[] actual = new int[split.test().size()], predicted = new int[actual.length];
        for (int i = 0; i < actual.length; i++) { var row = split.test().get(i); actual[i] = row.label(); predicted[i] = argmax(riskFit.network().predict(riskNorm.transform(row.features()))); }
        ModelEvaluationService.Metrics metrics = evaluation.evaluate(actual, predicted, 4);

        double[][] normalTrain = SyntheticDataGenerator.generateNormalAnomaly(2600, seed ^ 97);
        double[][] normalValidation = SyntheticDataGenerator.generateNormalAnomaly(900, seed ^ 101);
        FeatureNormalizer anomalyNorm = FeatureNormalizer.fit(normalTrain);
        double[][] aTrain = transform(normalTrain, anomalyNorm);
        NeuralNetwork ae = NeuralNetwork.random(new int[]{6,4,2,4,6}, new ActivationFunction[]{ActivationFunction.RELU,ActivationFunction.RELU,ActivationFunction.RELU,ActivationFunction.IDENTITY}, seed ^ 23);
        NetworkTrainer.TrainingResult anomalyFit = NetworkTrainer.train(ae, aTrain, aTrain, NetworkTrainer.Loss.MEAN_SQUARED_ERROR, 180, 32, .012, seed ^ 29);
        double[] validationErrors = new double[normalValidation.length];
        for (int i = 0; i < validationErrors.length; i++) validationErrors[i] = reconstructionError(anomalyFit.network(), anomalyNorm.transform(normalValidation[i]));
        double threshold = percentile(validationErrors, .95);
        Instant trainedAt = Instant.now();
        ModelInfo info = new ModelInfo(true, true, RISK_VERSION, ANOMALY_VERSION, trainedAt, seed,
                new int[]{10,16,8,4}, new int[]{6,4,2,4,6}, split.train().size(), split.validation().size(), split.test().size(),
                metrics.accuracy(), metrics.baselineAccuracy(), metrics.confusionMatrix(), FeatureSpec.RISK, FeatureSpec.ANOMALY, DISCLOSURE, LIMITATIONS);
        ModelStorageService storage = new ModelStorageService();
        storage.saveRisk(new ModelStorageService.ModelArtifact(RISK_VERSION, riskFit.network(), riskNorm, 0), output);
        storage.saveAnomaly(new ModelStorageService.ModelArtifact(ANOMALY_VERSION, anomalyFit.network(), anomalyNorm, threshold), output);
        storage.saveMetadata(info, output);
        System.out.printf("Risk test accuracy: %.4f; majority baseline: %.4f%n", metrics.accuracy(), metrics.baselineAccuracy());
        System.out.println("Confusion matrix (actual rows, predicted columns): " + Arrays.deepToString(metrics.confusionMatrix()));
        System.out.printf("Anomaly validation-normal 95th percentile threshold: %.8f%n", threshold);
        System.out.printf("Risk loss %.5f -> %.5f; anomaly loss %.6f -> %.6f%n", riskFit.lossHistory().get(0), riskFit.lossHistory().get(riskFit.lossHistory().size()-1), anomalyFit.lossHistory().get(0), anomalyFit.lossHistory().get(anomalyFit.lossHistory().size()-1));
        System.out.println("Saved versioned models to " + output.toAbsolutePath());
    }

    private static Path defaultOutput() { return Files.isDirectory(Path.of("src/main/java")) ? Path.of("src/main/resources/models") : Path.of("server/src/main/resources/models"); }
    private static double[][] transform(List<SyntheticDataGenerator.RiskSample> rows, FeatureNormalizer norm) { return rows.stream().map(s -> norm.transform(s.features())).toArray(double[][]::new); }
    private static double[][] transform(double[][] rows, FeatureNormalizer norm) { return Arrays.stream(rows).map(norm::transform).toArray(double[][]::new); }
    private static double[][] oneHot(List<SyntheticDataGenerator.RiskSample> rows) { double[][] y = new double[rows.size()][4]; for (int i=0;i<rows.size();i++) y[i][rows.get(i).label()]=1; return y; }
    static int argmax(double[] x) { int best = 0; for (int i=1;i<x.length;i++) if (x[i] > x[best]) best=i; return best; }
    static double reconstructionError(NeuralNetwork network, double[] normalized) { double[] out = network.predict(normalized); double e=0; for (int i=0;i<out.length;i++) e += Math.pow(out[i]-normalized[i],2); return e/out.length; }
    static double percentile(double[] values, double percentile) { double[] copy=values.clone(); Arrays.sort(copy); return copy[Math.min(copy.length-1, (int)Math.ceil(percentile*copy.length)-1)]; }
}
