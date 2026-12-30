package app.freerouting.rules;

import java.util.ArrayList;
import java.util.List;

/**
 * Numerical LightGBM booster parsed from the text dump of a regression model. Evaluation uses
 * {@code double} and a fixed tree order. The class does no file I/O.
 */
public final class RfLightGbmBooster {

  private final int featureCount;
  private final List<Tree> trees;

  private RfLightGbmBooster(int featureCount, List<Tree> trees) {
    this.featureCount = featureCount;
    this.trees = List.copyOf(trees);
  }

  /** Parses a LightGBM text model. */
  public static RfLightGbmBooster parse(String text, String sourceName) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("Layout model file is empty: " + sourceName);
    }
    String[] lines = text.split("\\R");
    int featureCount = -1;
    List<Tree> trees = new ArrayList<>();
    TreeBuilder current = null;
    for (String raw : lines) {
      String line = raw.strip();
      if (line.startsWith("max_feature_idx=")) {
        featureCount = Integer.parseInt(line.substring("max_feature_idx=".length()).strip()) + 1;
      } else if (line.startsWith("Tree=")) {
        if (current != null) {
          trees.add(current.build(sourceName));
        }
        current = new TreeBuilder();
      } else if (current != null) {
        current.read(line);
      }
    }
    if (current != null) {
      trees.add(current.build(sourceName));
    }
    if (featureCount < 1 || trees.isEmpty()) {
      throw new IllegalArgumentException("Layout model file has no trees: " + sourceName);
    }
    return new RfLightGbmBooster(featureCount, trees);
  }

  /** Returns the regression prediction for {@code features}. */
  public double predict(double[] features) {
    if (features == null || features.length != featureCount) {
      throw new IllegalArgumentException(
          "Layout model expected "
              + featureCount
              + " features, got "
              + (features == null ? 0 : features.length));
    }
    double sum = 0.0;
    for (Tree tree : trees) {
      sum += tree.predict(features);
    }
    return sum;
  }

  /** Returns the number of input features this booster expects. */
  public int featureCount() {
    return featureCount;
  }

  private record Tree(
      int[] splitFeature,
      double[] threshold,
      int[] decisionType,
      int[] leftChild,
      int[] rightChild,
      double[] leafValue,
      double shrinkage) {

    double predict(double[] features) {
      if (splitFeature.length == 0) {
        return leafValue[0];
      }
      int node = 0;
      while (node >= 0) {
        double value = features[splitFeature[node]];
        boolean defaultLeft = (decisionType[node] & 2) != 0;
        boolean goLeft;
        if (Double.isNaN(value)) {
          goLeft = defaultLeft;
        } else {
          goLeft = value <= threshold[node];
        }
        node = goLeft ? leftChild[node] : rightChild[node];
      }
      return leafValue[~node];
    }
  }

  private static final class TreeBuilder {
    private int[] splitFeature = new int[0];
    private double[] threshold = new double[0];
    private int[] decisionType = new int[0];
    private int[] leftChild = new int[0];
    private int[] rightChild = new int[0];
    private double[] leafValue = new double[0];
    private double shrinkage = 1.0;
    private int numLeaves = 0;

    void read(String line) {
      if (line.startsWith("num_leaves=")) {
        numLeaves = Integer.parseInt(line.substring("num_leaves=".length()).strip());
      } else if (line.startsWith("split_feature=")) {
        splitFeature = ints(line.substring("split_feature=".length()));
      } else if (line.startsWith("threshold=")) {
        threshold = doubles(line.substring("threshold=".length()));
      } else if (line.startsWith("decision_type=")) {
        decisionType = ints(line.substring("decision_type=".length()));
      } else if (line.startsWith("left_child=")) {
        leftChild = ints(line.substring("left_child=".length()));
      } else if (line.startsWith("right_child=")) {
        rightChild = ints(line.substring("right_child=".length()));
      } else if (line.startsWith("leaf_value=")) {
        leafValue = doubles(line.substring("leaf_value=".length()));
      } else if (line.startsWith("shrinkage=")) {
        shrinkage = Double.parseDouble(line.substring("shrinkage=".length()).strip());
      }
    }

    Tree build(String sourceName) {
      if (numLeaves < 1 || leafValue.length != numLeaves) {
        throw new IllegalArgumentException("Layout model tree is incomplete: " + sourceName);
      }
      if (numLeaves == 1) {
        return new Tree(
            new int[0], new double[0], new int[0], new int[0], new int[0], leafValue, shrinkage);
      }
      int nodes = numLeaves - 1;
      if (splitFeature.length != nodes
          || threshold.length != nodes
          || decisionType.length != nodes
          || leftChild.length != nodes
          || rightChild.length != nodes) {
        throw new IllegalArgumentException("Layout model tree arrays do not match: " + sourceName);
      }
      return new Tree(
          splitFeature, threshold, decisionType, leftChild, rightChild, leafValue, shrinkage);
    }
  }

  private static int[] ints(String text) {
    String trimmed = text.strip();
    if (trimmed.isEmpty()) {
      return new int[0];
    }
    String[] parts = trimmed.split("\\s+");
    int[] values = new int[parts.length];
    for (int i = 0; i < parts.length; i++) {
      values[i] = Integer.parseInt(parts[i]);
    }
    return values;
  }

  private static double[] doubles(String text) {
    String trimmed = text.strip();
    if (trimmed.isEmpty()) {
      return new double[0];
    }
    String[] parts = trimmed.split("\\s+");
    double[] values = new double[parts.length];
    for (int i = 0; i < parts.length; i++) {
      values[i] = Double.parseDouble(parts[i]);
    }
    return values;
  }
}
