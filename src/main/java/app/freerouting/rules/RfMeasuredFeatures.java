package app.freerouting.rules;

import java.util.Map;

/**
 * Builds the 57 {@code v23_measured} inputs: layout, reference layout, and layout minus reference.
 * A missing value stays {@code NaN}.
 */
public final class RfMeasuredFeatures {

  public static final String[] LAYOUT_KEYS = {
    "path_length_mm",
    "chain_copper_length_mm",
    "bend_count",
    "stub_length_total_mm",
    "return_via_count",
    "return_via_min_mm",
    "return_via_mean_mm",
    "ground_gap_min_mm",
    "ground_gap_mean_mm",
    "width_mean_mm",
    "width_min_mm",
    "width_max_mm",
    "z0_mean_ohm",
    "z0_std_ohm",
    "z0_min_ohm",
    "z0_max_ohm",
    "start_end_distance_mm",
    "n_signal_vias",
    "path_connected"
  };

  public static final String[] FEATURE_NAMES = featureNames();

  private RfMeasuredFeatures() {}

  /** Builds the model vector from measured layout and reference inputs. */
  public static double[] vector(Map<String, Double> layout, Map<String, Double> reference) {
    double[] features = new double[FEATURE_NAMES.length];
    int index = 0;
    for (String key : LAYOUT_KEYS) {
      features[index++] = value(layout, key);
    }
    for (String key : LAYOUT_KEYS) {
      features[index++] = value(reference, key);
    }
    for (String key : LAYOUT_KEYS) {
      double left = value(layout, key);
      double right = value(reference, key);
      features[index++] =
          Double.isFinite(left) && Double.isFinite(right) ? left - right : Double.NaN;
    }
    return features;
  }

  private static double value(Map<String, Double> inputs, String key) {
    if (inputs == null) {
      return Double.NaN;
    }
    Double raw = inputs.get(key);
    return raw == null || !Double.isFinite(raw) ? Double.NaN : raw;
  }

  private static String[] featureNames() {
    String[] names = new String[LAYOUT_KEYS.length * 3];
    int index = 0;
    for (String key : LAYOUT_KEYS) {
      names[index++] = "lay_" + key;
    }
    for (String key : LAYOUT_KEYS) {
      names[index++] = "ref_" + key;
    }
    for (String key : LAYOUT_KEYS) {
      names[index++] = "diff_" + key;
    }
    return names;
  }
}
