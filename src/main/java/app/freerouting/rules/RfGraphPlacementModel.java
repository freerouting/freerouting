package app.freerouting.rules;

import java.util.ArrayList;
import java.util.List;

/**
 * Graph network that suggests a position and a rotation for hidden parts from the parts they are
 * connected to (v26_2/B). Positions are in the KiCad frame, with y pointing down. Several trained
 * copies are averaged.
 */
public final class RfGraphPlacementModel {

  public static final int FEATURE_COUNT = 26;

  /** Weights of one trained copy. */
  public record Weights(
      int steps,
      double[][] input,
      double[][] message,
      double[][] self,
      double[][] position,
      double[] positionBias,
      double[][] rotation,
      double[] rotationBias,
      double[] rotationClasses) {

    /** Checks that every matrix has the expected shape. */
    public Weights {
      if (steps < 1 || steps > 64 || input == null || input.length != FEATURE_COUNT) {
        throw new IllegalArgumentException(
            "Graph placement network needs " + FEATURE_COUNT + " inputs and 1 to 64 steps");
      }
      int hidden = input[0] == null ? 0 : input[0].length;
      if (hidden < 1 || rotationClasses == null || rotationClasses.length == 0) {
        throw new IllegalArgumentException("Graph placement network is empty");
      }
      shape(input, FEATURE_COUNT, hidden);
      shape(message, hidden, hidden);
      shape(self, hidden, hidden);
      shape(position, hidden, 2);
      shape(rotation, hidden, rotationClasses.length);
      vector(positionBias, 2);
      vector(rotationBias, rotationClasses.length);
      vector(rotationClasses, rotationClasses.length);
    }

    private static void shape(double[][] matrix, int rows, int columns) {
      if (matrix == null || matrix.length != rows) {
        throw new IllegalArgumentException("Graph placement network has a wrong matrix shape");
      }
      for (double[] row : matrix) {
        vector(row, columns);
      }
    }

    private static void vector(double[] values, int length) {
      if (values == null || values.length != length) {
        throw new IllegalArgumentException("Graph placement network has a wrong vector shape");
      }
      for (double value : values) {
        if (!Double.isFinite(value)) {
          throw new IllegalArgumentException("Graph placement network has an invalid weight");
        }
      }
    }
  }

  /** One part of the graph. */
  public record Node(
      String kind,
      double width,
      double height,
      boolean bottom,
      boolean fixed,
      boolean rf,
      int pads,
      double x,
      double y,
      double rotation) {}

  /** One undirected connection. */
  public record Edge(int a, int b, double weight) {}

  /** Suggested pose in KiCad millimetres. */
  public record Pose(double x, double y, double rotation) {}

  private final List<Weights> members;

  /** Averages the given trained copies. */
  public RfGraphPlacementModel(List<Weights> members) {
    if (members == null || members.isEmpty()) {
      throw new IllegalArgumentException("Graph placement network has no weights");
    }
    for (Weights member : members) {
      if (!java.util.Arrays.equals(member.rotationClasses(), members.get(0).rotationClasses())) {
        throw new IllegalArgumentException("Graph placement networks use different rotations");
      }
    }
    this.members = List.copyOf(members);
  }

  /** Number of averaged copies. */
  public int memberCount() {
    return members.size();
  }

  /** Weight of one connection, as used in training. */
  public static double edgeWeight(boolean power, int fanout) {
    if (power) {
      return 0.15;
    }
    double weight = 1.0 / Math.max(1.0, StrictMath.log1p(fanout));
    return fanout > 12 ? weight * 0.25 : weight;
  }

  /**
   * Suggests poses for the hidden parts. {@code bounds} is the board box in KiCad millimetres. With
   * {@code refine}, the first guesses are shown to the network again as in its evaluation. Visible
   * parts get {@code null}.
   */
  public Pose[] predict(
      List<Node> nodes, List<Edge> edges, boolean[] hidden, double[] bounds, boolean refine) {
    int n = nodes.size();
    double cx = (bounds[0] + bounds[2]) / 2.0;
    double cy = (bounds[1] + bounds[3]) / 2.0;
    double scale = Math.max(1.0, Math.max(bounds[2] - bounds[0], bounds[3] - bounds[1]));
    List<List<double[]>> neighbours = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      neighbours.add(new ArrayList<>());
    }
    for (Edge edge : edges) {
      neighbours.get(edge.a()).add(new double[] {edge.b(), edge.weight()});
      neighbours.get(edge.b()).add(new double[] {edge.a(), edge.weight()});
    }
    double[] classes = members.get(0).rotationClasses();
    double[] sumX = new double[n];
    double[] sumY = new double[n];
    double[][] votes = new double[n][classes.length];
    for (Weights member : members) {
      double[][] pose = new double[n][];
      for (int i = 0; i < n; i++) {
        Node node = nodes.get(i);
        pose[i] = new double[] {node.x(), node.y(), node.rotation()};
      }
      double[][] probabilities = new double[n][];
      int rounds = refine ? member.steps() : 1;
      for (int round = 0; round < rounds; round++) {
        double[][] features = new double[n][];
        for (int i = 0; i < n; i++) {
          boolean hide = hidden[i] && round == 0;
          features[i] = features(nodes.get(i), hide, pose[i], cx, cy, scale);
        }
        double[][] state = forward(member, features, neighbours);
        double[][] next = pose.clone();
        for (int i = 0; i < n; i++) {
          if (!hidden[i]) {
            continue;
          }
          double sx = 0.0;
          double sy = 0.0;
          double sw = 0.0;
          for (double[] link : neighbours.get(i)) {
            int other = (int) link[0];
            if (round == 0 && hidden[other]) {
              continue;
            }
            sx += pose[other][0] * link[1];
            sy += pose[other][1] * link[1];
            sw += link[1];
          }
          double[] offset = linear(state[i], member.position(), member.positionBias());
          probabilities[i] = softmax(linear(state[i], member.rotation(), member.rotationBias()));
          next[i] =
              new double[] {
                (sw > 0.0 ? sx / sw : cx) + offset[0] * scale,
                (sw > 0.0 ? sy / sw : cy) + offset[1] * scale,
                classes[argmax(probabilities[i])]
              };
        }
        pose = next;
      }
      for (int i = 0; i < n; i++) {
        if (hidden[i]) {
          sumX[i] += pose[i][0] / members.size();
          sumY[i] += pose[i][1] / members.size();
          for (int k = 0; k < classes.length; k++) {
            votes[i][k] += probabilities[i][k];
          }
        }
      }
    }
    Pose[] result = new Pose[n];
    for (int i = 0; i < n; i++) {
      if (hidden[i]) {
        result[i] = new Pose(sumX[i], sumY[i], classes[argmax(votes[i])]);
      }
    }
    return result;
  }

  private static double[] features(
      Node node, boolean hidden, double[] pose, double cx, double cy, double scale) {
    double[] row = new double[FEATURE_COUNT];
    int kind = RfLayoutKind.KINDS.length - 1;
    for (int i = 0; i < RfLayoutKind.KINDS.length; i++) {
      if (RfLayoutKind.KINDS[i].equals(node.kind())) {
        kind = i;
      }
    }
    row[kind] = 1.0;
    row[13] = StrictMath.log1p(node.width() > 0.0 ? node.width() : 1.0);
    row[14] = StrictMath.log1p(node.height() > 0.0 ? node.height() : 1.0);
    row[15] = node.bottom() ? 1.0 : 0.0;
    row[16] = node.fixed() ? 1.0 : 0.0;
    row[17] = node.rf() ? 1.0 : 0.0;
    row[20] = StrictMath.log1p(node.pads());
    if (hidden) {
      row[25] = 1.0;
    } else {
      double angle = Math.toRadians(pose[2]);
      row[21] = 1.0;
      row[22] = (pose[0] - cx) / scale;
      row[23] = (pose[1] - cy) / scale;
      row[24] = StrictMath.sin(angle);
      row[25] = StrictMath.cos(angle);
    }
    return row;
  }

  private static double[][] forward(
      Weights w, double[][] features, List<List<double[]>> neighbours) {
    int n = features.length;
    double[][] state = new double[n][];
    for (int i = 0; i < n; i++) {
      state[i] = tanh(linear(features[i], w.input(), null));
    }
    for (int step = 0; step < w.steps(); step++) {
      double[][] next = new double[n][];
      for (int i = 0; i < n; i++) {
        double[] message = state[i].clone();
        double degree = 1.0;
        for (double[] link : neighbours.get(i)) {
          double[] other = state[(int) link[0]];
          degree += link[1];
          for (int k = 0; k < message.length; k++) {
            message[k] += link[1] * other[k];
          }
        }
        for (int k = 0; k < message.length; k++) {
          message[k] /= degree;
        }
        double[] sum = linear(state[i], w.self(), null);
        double[] passed = linear(message, w.message(), null);
        for (int k = 0; k < sum.length; k++) {
          sum[k] += passed[k];
        }
        next[i] = tanh(sum);
      }
      state = next;
    }
    return state;
  }

  private static double[] linear(double[] in, double[][] matrix, double[] bias) {
    double[] out = bias == null ? new double[matrix[0].length] : bias.clone();
    for (int i = 0; i < in.length; i++) {
      double value = in[i];
      if (value == 0.0) {
        continue;
      }
      double[] row = matrix[i];
      for (int k = 0; k < out.length; k++) {
        out[k] += value * row[k];
      }
    }
    return out;
  }

  private static double[] tanh(double[] values) {
    for (int i = 0; i < values.length; i++) {
      values[i] = StrictMath.tanh(values[i]);
    }
    return values;
  }

  private static double[] softmax(double[] logits) {
    double max = logits[argmax(logits)];
    double sum = 0.0;
    for (int i = 0; i < logits.length; i++) {
      logits[i] = StrictMath.exp(logits[i] - max);
      sum += logits[i];
    }
    for (int i = 0; i < logits.length; i++) {
      logits[i] /= sum;
    }
    return logits;
  }

  private static int argmax(double[] values) {
    int best = 0;
    for (int i = 1; i < values.length; i++) {
      if (values[i] > values[best]) {
        best = i;
      }
    }
    return best;
  }
}
