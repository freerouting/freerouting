package app.freerouting.rules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned RF surrogate model. Evaluation uses {@code double} and {@link StrictMath} in one fixed
 * order. The class does no file I/O and holds no random state.
 */
public final class RfSurrogateModel {

  public static final String FORMAT = "freerouting-rf-surrogate";
  public static final int VERSION = 1;
  public static final int FEATURE_COUNT = 47;
  public static final int MEASURED_FEATURE_COUNT = 57;
  public static final String MEASURED_MODEL_ID = "v23_measured";

  private final String modelId;
  private final String licence;
  private final String checksumSha256;
  private final String[] featureNames;
  private final double[] sharedMedian;
  private final double[] rangeMin;
  private final double[] rangeMax;
  private final int[] supportedFrequenciesMhz;
  private final double frequencyTolerance;
  private final Map<String, Double> idealS11;
  private final List<TargetModel> targets;

  /** Creates a validated model. The arrays are copied. */
  public RfSurrogateModel(
      String modelId,
      String licence,
      String checksumSha256,
      String[] featureNames,
      double[] sharedMedian,
      double[] rangeMin,
      double[] rangeMax,
      int[] supportedFrequenciesMhz,
      double frequencyTolerance,
      Map<String, Double> idealS11,
      List<TargetModel> targets) {
    this.modelId = modelId;
    this.licence = licence;
    this.checksumSha256 = checksumSha256;
    this.featureNames = featureNames.clone();
    this.sharedMedian = sharedMedian.clone();
    this.rangeMin = rangeMin.clone();
    this.rangeMax = rangeMax.clone();
    this.supportedFrequenciesMhz = supportedFrequenciesMhz.clone();
    this.frequencyTolerance = frequencyTolerance;
    this.idealS11 = Map.copyOf(idealS11);
    this.targets = List.copyOf(targets);
    validate();
  }

  /** Model identifier stored in the file. */
  public String modelId() {
    return modelId;
  }

  /** Licence of the trained model. */
  public String licence() {
    return licence;
  }

  /** SHA-256 checksum of the model file. */
  public String checksumSha256() {
    return checksumSha256;
  }

  /** Feature names in model order. */
  public String[] featureNames() {
    return featureNames.clone();
  }

  /** Number of features in this model. */
  public int featureCount() {
    return featureNames.length;
  }

  /** Returns {@code true} when this model uses the measured v23 inputs. */
  public boolean usesMeasuredInputs() {
    return MEASURED_MODEL_ID.equals(modelId);
  }

  /** Returns {@code true} when a target of that name is present. */
  public boolean hasTarget(String targetName) {
    for (TargetModel target : targets) {
      if (target.name.equals(targetName)) {
        return true;
      }
    }
    return false;
  }

  /** Frequencies the model can score, in MHz. */
  public int[] supportedFrequenciesMhz() {
    return supportedFrequenciesMhz.clone();
  }

  /** Relative frequency tolerance used when choosing a model. */
  public double frequencyTolerance() {
    return frequencyTolerance;
  }

  /** Ideal |S11| for {@code bandKey} at 145 or 870 MHz. */
  public double idealS11(String bandKey, String frequencyName) {
    Double value = idealS11.get(bandKey + ":" + frequencyName);
    if (value == null) {
      throw new IllegalArgumentException(
          "ideal S11 is missing for " + bandKey + " " + frequencyName);
    }
    return value;
  }

  /**
   * Nearest supported frequency in MHz, or {@code null} when {@code frequencyMhz} is outside the
   * tolerance.
   */
  public Integer nearestFrequencyMhz(double frequencyMhz) {
    Integer best = null;
    double bestDelta = Double.POSITIVE_INFINITY;
    for (int supported : supportedFrequenciesMhz) {
      double delta = StrictMath.abs(frequencyMhz - supported) / supported;
      if (delta < bestDelta) {
        bestDelta = delta;
        best = supported;
      }
    }
    if (best == null || bestDelta > frequencyTolerance) {
      return null;
    }
    return best;
  }

  /** Returns the first feature outside the training range, or {@code null}. */
  public String featureOutsideRange(double[] features) {
    List<String> outside = featuresOutsideRange(features);
    return outside.isEmpty() ? null : outside.get(0);
  }

  /** Returns every finite feature outside the training range. Missing values are skipped. */
  public List<String> featuresOutsideRange(double[] features) {
    List<String> outside = new ArrayList<>();
    if (features.length != featureNames.length) {
      outside.add("feature count " + features.length);
      return outside;
    }
    for (int i = 0; i < featureNames.length; i++) {
      double value = features[i];
      if (!Double.isFinite(value)) {
        continue;
      }
      if (value < rangeMin[i] || value > rangeMax[i]) {
        outside.add(featureNames[i]);
      }
    }
    return outside;
  }

  /**
   * Predicts one target. {@code v22_comp_fixed} replaces a missing value with that target's
   * training median. {@code v23_measured} keeps NaN, because LightGBM treats NaN as missing. Tree
   * leaf values already include shrinkage.
   */
  public double predict(String targetName, double[] rawFeatures) {
    TargetModel target = target(targetName);
    double[] features =
        usesMeasuredInputs() ? copyRaw(rawFeatures) : impute(rawFeatures, target.imputeMedian);
    double sum = 0.0;
    for (Tree tree : target.trees) {
      sum += evaluateTree(tree, features);
    }
    return sum;
  }

  /** Known gate mean absolute error of one target. */
  public double knownError(String targetName) {
    return target(targetName).knownErrorMae;
  }

  /**
   * Combined chain score. Higher is better: predicted {@code dS21} minus predicted {@code dS11},
   * because the labels are sample dB minus the family-anchor dB.
   */
  public Score score(int frequencyMhz, double[] rawFeatures) {
    String s11 = "dS11_" + frequencyMhz;
    String s21 = "dS21_" + frequencyMhz;
    double predictedS21 = predict(s21, rawFeatures);
    if (!hasTarget(s11)) {
      // dS11_145 did not pass for v23_measured, so the score uses only the passed target.
      return new Score(predictedS21, Double.NaN, predictedS21, knownError(s21), frequencyMhz);
    }
    double predictedS11 = predict(s11, rawFeatures);
    double error = knownError(s11) + knownError(s21);
    return new Score(predictedS21 - predictedS11, predictedS11, predictedS21, error, frequencyMhz);
  }

  private TargetModel target(String targetName) {
    for (TargetModel target : targets) {
      if (target.name.equals(targetName)) {
        return target;
      }
    }
    throw new IllegalArgumentException("unsupported surrogate target " + targetName);
  }

  private double[] copyRaw(double[] rawFeatures) {
    if (rawFeatures.length != featureNames.length) {
      throw new IllegalArgumentException("feature count must be " + featureNames.length);
    }
    return rawFeatures.clone();
  }

  private double[] impute(double[] rawFeatures, double[] median) {
    if (rawFeatures.length != featureNames.length) {
      throw new IllegalArgumentException("feature count must be " + featureNames.length);
    }
    double[] features = new double[featureNames.length];
    for (int i = 0; i < featureNames.length; i++) {
      double value = rawFeatures[i];
      features[i] = Double.isFinite(value) ? value : median[i];
    }
    return features;
  }

  private static double evaluateTree(Tree tree, double[] features) {
    int index = 0;
    while (true) {
      Node node = tree.nodes.get(index);
      if (node.leaf) {
        return node.leafValue;
      }
      double value = features[node.feature];
      boolean missing = isMissing(value, node.missingType);
      boolean goLeft;
      if (missing) {
        goLeft = node.defaultLeft;
      } else if ("<=".equals(node.decision)) {
        goLeft = value <= node.threshold;
      } else {
        throw new IllegalArgumentException("unsupported decision " + node.decision);
      }
      index = goLeft ? node.left : node.right;
    }
  }

  private static boolean isMissing(double value, String missingType) {
    if (!Double.isFinite(value)) {
      return true;
    }
    if ("Zero".equals(missingType)) {
      return StrictMath.abs(value) <= 1.0e-35;
    }
    if ("NaN".equals(missingType)) {
      return Double.isNaN(value);
    }
    return false;
  }

  private void validate() {
    int count = featureNames.length;
    if (count != FEATURE_COUNT && count != MEASURED_FEATURE_COUNT) {
      throw new IllegalArgumentException(
          "surrogate model must have "
              + FEATURE_COUNT
              + " or "
              + MEASURED_FEATURE_COUNT
              + " features");
    }
    if (sharedMedian.length != count || rangeMin.length != count || rangeMax.length != count) {
      throw new IllegalArgumentException("surrogate model feature arrays do not match");
    }
    if (targets.isEmpty()) {
      throw new IllegalArgumentException("surrogate model has no targets");
    }
    for (TargetModel target : targets) {
      if (target.imputeMedian.length != count) {
        throw new IllegalArgumentException("imputation length mismatch for " + target.name);
      }
      if (target.trees.isEmpty()) {
        throw new IllegalArgumentException("target " + target.name + " has no trees");
      }
    }
  }

  /** One LightGBM tree. Node 0 is the root. */
  public static final class Tree {
    public final List<Node> nodes;

    /** Creates a tree from its nodes. Node 0 is the root. */
    public Tree(List<Node> nodes) {
      this.nodes = List.copyOf(nodes);
    }
  }

  /** Split or leaf. Leaf nodes ignore the split fields. */
  public static final class Node {
    public final boolean leaf;
    public final double leafValue;
    public final int feature;
    public final double threshold;
    public final int left;
    public final int right;
    public final boolean defaultLeft;
    public final String missingType;
    public final String decision;

    private Node(
        boolean leaf,
        double leafValue,
        int feature,
        double threshold,
        int left,
        int right,
        boolean defaultLeft,
        String missingType,
        String decision) {
      this.leaf = leaf;
      this.leafValue = leafValue;
      this.feature = feature;
      this.threshold = threshold;
      this.left = left;
      this.right = right;
      this.defaultLeft = defaultLeft;
      this.missingType = missingType;
      this.decision = decision;
    }

    /** Creates a leaf node. */
    public static Node leaf(double value) {
      return new Node(true, value, 0, 0.0, 0, 0, false, "None", "<=");
    }

    /** Creates a split node. */
    public static Node split(
        int feature,
        double threshold,
        int left,
        int right,
        boolean defaultLeft,
        String missingType,
        String decision) {
      return new Node(
          false, 0.0, feature, threshold, left, right, defaultLeft, missingType, decision);
    }
  }

  /** One regression target. */
  public static final class TargetModel {
    public final String name;
    public final int frequencyMhz;
    public final double knownErrorMae;
    public final double[] imputeMedian;
    public final List<Tree> trees;

    /** Creates one regression target. */
    public TargetModel(
        String name,
        int frequencyMhz,
        double knownErrorMae,
        double[] imputeMedian,
        List<Tree> trees) {
      this.name = name;
      this.frequencyMhz = frequencyMhz;
      this.knownErrorMae = knownErrorMae;
      this.imputeMedian = imputeMedian.clone();
      this.trees = List.copyOf(trees);
    }
  }

  /** Combined prediction for one frequency. */
  public record Score(
      double value, double deltaS11, double deltaS21, double knownError, int frequencyMhz) {}

  /** Builds an ideal-S11 lookup keyed as {@code band:frequency}. */
  public static Map<String, Double> idealLookup(
      double vhf145, double vhf870, double uhf145, double uhf870, double both145, double both870) {
    Map<String, Double> map = new LinkedHashMap<>();
    map.put("VHF:145", vhf145);
    map.put("VHF:870", vhf870);
    map.put("UHF:145", uhf145);
    map.put("UHF:870", uhf870);
    map.put("VHF+UHF:145", both145);
    map.put("VHF+UHF:870", both870);
    return map;
  }

  /** Empty list helper for tests. */
  public static List<Tree> treeList(Tree... trees) {
    List<Tree> list = new ArrayList<>();
    for (Tree tree : trees) {
      list.add(tree);
    }
    return list;
  }
}
