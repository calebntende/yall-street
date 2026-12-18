package com.neueda.leap.insights.ml;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Versioned JSON persistence. Runtime loads classpath resources only; CLI may write to a source directory. */
@Service
public class ModelStorageService {
    private static final ObjectMapper JSON = new ObjectMapper();
    public record ModelArtifact(String version, NeuralNetwork network, FeatureNormalizer normalizer, double threshold) {}
    private final ClassLoader loader;
    private final Path directory;

    public ModelStorageService() { this(Thread.currentThread().getContextClassLoader(), null); }
    public ModelStorageService(ClassLoader loader) { this(loader, null); }
    public ModelStorageService(Path directory) { this(null, directory); }
    private ModelStorageService(ClassLoader loader, Path directory) { this.loader = loader == null ? ModelStorageService.class.getClassLoader() : loader; this.directory = directory; }

    public ModelArtifact loadRisk() throws IOException { return readArtifact("portfolio-risk-v1.json"); }
    public ModelArtifact loadAnomaly() throws IOException { return readArtifact("anomaly-v1.json"); }
    public ModelInfo loadMetadata() throws IOException {
        JsonNode root = readTree("model-metadata-v1.json");
        return new ModelInfo(root.path("riskAvailable").asBoolean(), root.path("anomalyAvailable").asBoolean(), root.path("riskModelVersion").asText(), root.path("anomalyModelVersion").asText(),
                Instant.parse(root.path("trainedAt").asText()), root.path("seed").asLong(), ints(root.path("riskArchitecture")), ints(root.path("anomalyArchitecture")),
                root.path("trainSize").asInt(), root.path("validationSize").asInt(), root.path("testSize").asInt(), root.path("testAccuracy").asDouble(), root.path("baselineAccuracy").asDouble(),
                matrix(root.path("confusionMatrix")), strings(root.path("riskFeatureNames")), strings(root.path("anomalyFeatureNames")), root.path("trainingDataDisclosure").asText(), root.path("limitations").asText());
    }

    public void saveRisk(ModelArtifact artifact, Path outputDirectory) throws IOException { writeArtifact("portfolio-risk-v1.json", artifact, outputDirectory); }
    public void saveAnomaly(ModelArtifact artifact, Path outputDirectory) throws IOException { writeArtifact("anomaly-v1.json", artifact, outputDirectory); }
    public void saveMetadata(ModelInfo info, Path outputDirectory) throws IOException {
        ObjectNode root = JSON.createObjectNode(); root.put("formatVersion", 1); root.put("riskAvailable", info.riskAvailable()); root.put("anomalyAvailable", info.anomalyAvailable());
        root.put("riskModelVersion", info.riskModelVersion()); root.put("anomalyModelVersion", info.anomalyModelVersion()); root.put("trainedAt", info.trainedAt().toString()); root.put("seed", info.seed());
        ints(root.putArray("riskArchitecture"), info.riskArchitecture()); ints(root.putArray("anomalyArchitecture"), info.anomalyArchitecture());
        root.put("trainSize", info.trainSize()); root.put("validationSize", info.validationSize()); root.put("testSize", info.testSize()); root.put("testAccuracy", info.testAccuracy()); root.put("baselineAccuracy", info.baselineAccuracy());
        ArrayNode cm = root.putArray("confusionMatrix"); for (int[] row : info.confusionMatrix()) ints(cm.addArray(), row);
        strings(root.putArray("riskFeatureNames"), info.riskFeatureNames()); strings(root.putArray("anomalyFeatureNames"), info.anomalyFeatureNames());
        root.put("trainingDataDisclosure", info.trainingDataDisclosure()); root.put("limitations", info.limitations());
        Files.createDirectories(outputDirectory); JSON.writerWithDefaultPrettyPrinter().writeValue(outputDirectory.resolve("model-metadata-v1.json").toFile(), root);
    }

    private ModelArtifact readArtifact(String filename) throws IOException {
        JsonNode root = readTree(filename);
        if (root.path("formatVersion").asInt(-1) != 1) throw new IOException("Unsupported model artifact version");
        double[] means = doubles(root.path("normalizer").path("means")), scales = doubles(root.path("normalizer").path("scales"));
        FeatureNormalizer normalizer = FeatureNormalizer.of(means, scales, root.path("normalizer").path("clamp").asDouble());
        return new ModelArtifact(root.path("modelVersion").asText(), NeuralNetwork.fromJson(root.path("network").toString()), normalizer, root.path("threshold").asDouble());
    }
    private void writeArtifact(String filename, ModelArtifact artifact, Path outputDirectory) throws IOException {
        ObjectNode root = JSON.createObjectNode(); root.put("formatVersion", 1); root.put("modelVersion", artifact.version()); root.put("threshold", artifact.threshold());
        root.set("network", JSON.readTree(artifact.network().toJson())); ObjectNode norm = root.putObject("normalizer"); doubles(norm.putArray("means"), artifact.normalizer().means()); doubles(norm.putArray("scales"), artifact.normalizer().scales()); norm.put("clamp", artifact.normalizer().clamp());
        Files.createDirectories(outputDirectory); JSON.writerWithDefaultPrettyPrinter().writeValue(outputDirectory.resolve(filename).toFile(), root);
    }
    private JsonNode readTree(String filename) throws IOException {
        if (directory != null) return JSON.readTree(directory.resolve(filename).toFile());
        String resource = "models/" + filename;
        try (InputStream in = loader.getResourceAsStream(resource)) { if (in == null) throw new IOException("Missing classpath model resource: /" + resource); return JSON.readTree(in); }
    }
    private static double[] doubles(JsonNode n) { double[] a = new double[n.size()]; for (int i = 0; i < a.length; i++) a[i] = n.get(i).asDouble(); return a; }
    private static void doubles(ArrayNode n, double[] a) { for (double v : a) n.add(v); }
    private static int[] ints(JsonNode n) { int[] a = new int[n.size()]; for (int i = 0; i < a.length; i++) a[i] = n.get(i).asInt(); return a; }
    private static void ints(ArrayNode n, int[] a) { for (int v : a) n.add(v); }
    private static int[][] matrix(JsonNode n) { int[][] a = new int[n.size()][]; for (int i = 0; i < a.length; i++) a[i] = ints(n.get(i)); return a; }
    private static List<String> strings(JsonNode n) { List<String> a = new ArrayList<>(); n.forEach(v -> a.add(v.asText())); return a; }
    private static void strings(ArrayNode n, List<String> a) { for (String value : a) n.add(value); }
}
