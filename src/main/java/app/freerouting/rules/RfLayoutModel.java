package app.freerouting.rules;

/**
 * Trained layout placement model. It predicts normalized x, y and rotation sine and cosine from
 * component identities and the Edge.Cuts bounding box. Pour and path models are not used.
 */
public final class RfLayoutModel {

  public static final int FEATURE_COUNT = 21;

  private final RfLightGbmBooster normalizedX;
  private final RfLightGbmBooster normalizedY;
  private final RfLightGbmBooster rotationSine;
  private final RfLightGbmBooster rotationCosine;

  /**
   * Creates a layout placement model from the four trained boosters.
   *
   * @param normalizedX booster for normalized x
   * @param normalizedY booster for normalized y
   * @param rotationSine booster for rotation sine
   * @param rotationCosine booster for rotation cosine
   */
  public RfLayoutModel(
      RfLightGbmBooster normalizedX,
      RfLightGbmBooster normalizedY,
      RfLightGbmBooster rotationSine,
      RfLightGbmBooster rotationCosine) {
    if (normalizedX == null
        || normalizedY == null
        || rotationSine == null
        || rotationCosine == null) {
      throw new IllegalArgumentException("Layout model is missing a placement booster");
    }
    if (normalizedX.featureCount() != FEATURE_COUNT
        || normalizedY.featureCount() != FEATURE_COUNT
        || rotationSine.featureCount() != FEATURE_COUNT
        || rotationCosine.featureCount() != FEATURE_COUNT) {
      throw new IllegalArgumentException("Layout model feature count is not " + FEATURE_COUNT);
    }
    this.normalizedX = normalizedX;
    this.normalizedY = normalizedY;
    this.rotationSine = rotationSine;
    this.rotationCosine = rotationCosine;
  }

  /** Builds the 21-feature row used at training time. Stored x, y and rotation are not inputs. */
  public static double[] features(
      String kind,
      boolean rfPath,
      boolean bottom,
      int index,
      int partCount,
      double boardWidthMm,
      double boardHeightMm,
      String band) {
    double[] row = new double[FEATURE_COUNT];
    String resolved = kind == null ? "other" : kind;
    boolean known = false;
    for (int i = 0; i < RfLayoutKind.KINDS.length; i++) {
      if (RfLayoutKind.KINDS[i].equals(resolved)) {
        row[i] = 1.0;
        known = true;
        break;
      }
    }
    if (!known) {
      row[RfLayoutKind.KINDS.length - 1] = 1.0;
    }
    row[13] = rfPath ? 1.0 : 0.0;
    row[14] = bottom ? 1.0 : 0.0;
    row[15] = (double) index / Math.max(partCount - 1, 1);
    row[16] = Math.log1p(partCount);
    row[17] = boardWidthMm;
    row[18] = boardHeightMm;
    double[] flags = bandFlags(band);
    row[19] = flags[0];
    row[20] = flags[1];
    return row;
  }

  /** Predicts KiCad millimetre x, y and rotation for one feature row. */
  public Pose predict(double[] features, double x0, double y0, double x1, double y1) {
    double normalizedPredictedX = normalizedX.predict(features);
    double normalizedPredictedY = normalizedY.predict(features);
    double sin = rotationSine.predict(features);
    double cos = rotationCosine.predict(features);
    double width = Math.max(x1 - x0, 1.0e-6);
    double height = Math.max(y1 - y0, 1.0e-6);
    double degrees = Math.toDegrees(StrictMath.atan2(sin, cos));
    if (degrees < 0.0) {
      degrees += 360.0;
    }
    return new Pose(x0 + normalizedPredictedX * width, y0 + normalizedPredictedY * height, degrees);
  }

  private static double[] bandFlags(String band) {
    String text = band == null ? "" : band.toUpperCase();
    double uhf = text.contains("UHF") ? 1.0 : 0.0;
    double vhf = text.contains("VHF") ? 1.0 : 0.0;
    if (uhf == 0.0 && vhf == 0.0) {
      uhf = 1.0;
    }
    return new double[] {uhf, vhf};
  }

  /** Predicted placement in KiCad millimetres. */
  public record Pose(double xmm, double ymm, double rotationDegrees) {}
}
