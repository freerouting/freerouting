package app.freerouting.board.signalintegrity.models;

/**
 * Dedicated, bounded per-layer copper area-fraction density field (independent of {@code
 * BoardFieldContext}, which stores blurred repulsion charge rather than copper density).
 */
public record CopperDensityField(
    int layerCount,
    int width,
    int height,
    float[] densityByLayerCell,
    double minDensity,
    double maxDensity,
    double imbalanceRatio) {

  /** Hard per-axis cell cap keeping memory bounded ({@code <= 16 KB} per layer). */
  public static final int MAX_CELLS_PER_AXIS = 64;

  /** Bounds-checked density lookup returning {@code 0.0f} if indices are out of range. */
  public float densityAt(int layer, int x, int y) {
    if (densityByLayerCell == null
        || layer < 0
        || layer >= layerCount
        || x < 0
        || x >= width
        || y < 0
        || y >= height) {
      return 0.0f;
    }
    int idx = (layer * width * height) + (y * width) + x;
    return idx < densityByLayerCell.length ? densityByLayerCell[idx] : 0.0f;
  }
}
