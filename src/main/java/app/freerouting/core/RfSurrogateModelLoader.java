package app.freerouting.core;

import app.freerouting.rules.RfMeasuredFeatures;
import app.freerouting.rules.RfSurrogateFeatures;
import app.freerouting.rules.RfSurrogateModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Loads and validates a versioned RF surrogate model file. */
public final class RfSurrogateModelLoader {

  private RfSurrogateModelLoader() {}

  /**
   * Loads {@code path}. A missing path is not loaded here. A damaged or unsupported file throws
   * {@link IllegalArgumentException} with a clear message.
   */
  public static RfSurrogateModel load(Path path) {
    if (path == null) {
      throw new IllegalArgumentException("RF surrogate model path is missing");
    }
    if (!Files.isRegularFile(path)) {
      throw new IllegalArgumentException("RF surrogate model file was not found: " + path);
    }
    String text;
    try {
      text = Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalArgumentException("RF surrogate model file could not be read: " + path, e);
    }
    return parse(text, path.toString());
  }

  /** Parses model text. Used by tests with made-up weights. */
  public static RfSurrogateModel parse(String text, String sourceName) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("RF surrogate model file is empty: " + sourceName);
    }
    JsonObject root;
    try {
      root = JsonParser.parseString(text).getAsJsonObject();
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "RF surrogate model file is not valid JSON: " + sourceName, e);
    }
    String format = string(root, "format");
    int version = integer(root, "version");
    if (!RfSurrogateModel.FORMAT.equals(format) || version != RfSurrogateModel.VERSION) {
      throw new IllegalArgumentException(
          "RF surrogate model format is unsupported: " + format + " version " + version);
    }
    String checksum = string(root, "checksum_sha256");
    String actual = checksumOf(text, checksum);
    if (!checksum.equalsIgnoreCase(actual)) {
      throw new IllegalArgumentException(
          "RF surrogate model checksum does not match: " + sourceName);
    }
    String modelId = string(root, "model_id");
    String[] expected = expectedFeatures(modelId);
    String[] featureNames = strings(root.getAsJsonArray("feature_names"));
    if (featureNames.length != expected.length) {
      throw new IllegalArgumentException("RF surrogate model feature list is incomplete");
    }
    for (int i = 0; i < featureNames.length; i++) {
      if (!expected[i].equals(featureNames[i])) {
        throw new IllegalArgumentException(
            "RF surrogate model feature order differs at " + featureNames[i]);
      }
    }
    JsonArray ranges = root.getAsJsonArray("training_range");
    double[] rangeMin = new double[expected.length];
    double[] rangeMax = new double[expected.length];
    if (ranges == null || ranges.size() != expected.length) {
      throw new IllegalArgumentException("RF surrogate model training range is incomplete");
    }
    for (int i = 0; i < ranges.size(); i++) {
      JsonObject range = ranges.get(i).getAsJsonObject();
      rangeMin[i] = range.get("min").getAsDouble();
      rangeMax[i] = range.get("max").getAsDouble();
    }
    int[] frequencies = ints(root.getAsJsonArray("supported_frequencies_mhz"));
    double tolerance = root.get("frequency_tolerance").getAsDouble();
    Map<String, Double> ideal =
        root.has("ideal_s11") && root.get("ideal_s11").isJsonObject()
            ? idealMap(root.getAsJsonObject("ideal_s11"))
            : Map.of();
    if (!RfSurrogateModel.MEASURED_MODEL_ID.equals(modelId) && ideal.isEmpty()) {
      throw new IllegalArgumentException("RF surrogate model is missing ideal_s11");
    }
    List<RfSurrogateModel.TargetModel> targets = new ArrayList<>();
    JsonArray models = root.getAsJsonArray("models");
    if (models == null || models.isEmpty()) {
      throw new IllegalArgumentException("RF surrogate model has no trees");
    }
    for (JsonElement element : models) {
      JsonObject model = element.getAsJsonObject();
      List<RfSurrogateModel.Tree> trees = new ArrayList<>();
      for (JsonElement treeElement : model.getAsJsonArray("trees")) {
        JsonArray nodes = treeElement.getAsJsonObject().getAsJsonArray("nodes");
        List<RfSurrogateModel.Node> parsed = new ArrayList<>();
        for (JsonElement nodeElement : nodes) {
          JsonObject node = nodeElement.getAsJsonObject();
          if (node.has("leaf")) {
            parsed.add(RfSurrogateModel.Node.leaf(node.get("leaf").getAsDouble()));
          } else {
            parsed.add(
                RfSurrogateModel.Node.split(
                    node.get("feature").getAsInt(),
                    node.get("threshold").getAsDouble(),
                    node.get("left").getAsInt(),
                    node.get("right").getAsInt(),
                    node.get("default_left").getAsBoolean(),
                    node.get("missing_type").getAsString(),
                    node.get("decision").getAsString()));
          }
        }
        trees.add(new RfSurrogateModel.Tree(parsed));
      }
      targets.add(
          new RfSurrogateModel.TargetModel(
              model.get("target").getAsString(),
              model.get("frequency_mhz").getAsInt(),
              model.get("known_error_mae").getAsDouble(),
              doubles(model.getAsJsonArray("impute_median"), expected.length),
              trees));
    }
    double[] sharedMedian =
        doubles(root.getAsJsonObject("imputation").getAsJsonArray("median"), expected.length);
    return new RfSurrogateModel(
        modelId,
        string(root, "licence"),
        checksum,
        featureNames,
        sharedMedian,
        rangeMin,
        rangeMax,
        frequencies,
        tolerance,
        ideal,
        targets);
  }

  private static String checksumOf(String text, String checksum) {
    String zero = "0".repeat(64);
    String normalized =
        text.replaceFirst(
            "\"checksum_sha256\"\\s*:\\s*\"" + checksum + "\"",
            "\"checksum_sha256\": \"" + zero + "\"");
    if (normalized.equals(text)) {
      throw new IllegalArgumentException(
          "RF surrogate model checksum field is missing or malformed");
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required", e);
    }
  }

  private static Map<String, Double> idealMap(JsonObject ideal) {
    Map<String, Double> map = new LinkedHashMap<>();
    for (String band : List.of("VHF", "UHF", "VHF+UHF")) {
      JsonObject values = ideal.getAsJsonObject(band);
      map.put(band + ":145", values.get("145").getAsDouble());
      map.put(band + ":870", values.get("870").getAsDouble());
    }
    return map;
  }

  private static String string(JsonObject object, String name) {
    if (object == null || !object.has(name) || object.get(name).isJsonNull()) {
      throw new IllegalArgumentException("RF surrogate model is missing " + name);
    }
    return object.get(name).getAsString();
  }

  private static int integer(JsonObject object, String name) {
    if (object == null || !object.has(name)) {
      throw new IllegalArgumentException("RF surrogate model is missing " + name);
    }
    return object.get(name).getAsInt();
  }

  private static String[] strings(JsonArray array) {
    if (array == null) {
      throw new IllegalArgumentException("RF surrogate model feature list is missing");
    }
    String[] values = new String[array.size()];
    for (int i = 0; i < array.size(); i++) {
      values[i] = array.get(i).getAsString();
    }
    return values;
  }

  private static String[] expectedFeatures(String modelId) {
    if (RfSurrogateModel.MEASURED_MODEL_ID.equals(modelId)) {
      return RfMeasuredFeatures.FEATURE_NAMES;
    }
    if ("v22_comp_fixed".equals(modelId) || "tiny-test".equals(modelId)) {
      return RfSurrogateFeatures.FEATURE_NAMES;
    }
    throw new IllegalArgumentException("RF surrogate model id is unsupported: " + modelId);
  }

  private static double[] doubles(JsonArray array, int expected) {
    if (array == null || array.size() != expected) {
      throw new IllegalArgumentException("RF surrogate model median list is incomplete");
    }
    double[] values = new double[array.size()];
    for (int i = 0; i < array.size(); i++) {
      if (array.get(i) == null || array.get(i).isJsonNull()) {
        values[i] = Double.NaN;
      } else {
        values[i] = array.get(i).getAsDouble();
      }
    }
    return values;
  }

  private static int[] ints(JsonArray array) {
    if (array == null || array.isEmpty()) {
      throw new IllegalArgumentException("RF surrogate model has no supported frequencies");
    }
    int[] values = new int[array.size()];
    for (int i = 0; i < array.size(); i++) {
      values[i] = array.get(i).getAsInt();
    }
    return values;
  }
}
