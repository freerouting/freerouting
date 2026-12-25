package app.freerouting.board.signalintegrity.model;

import java.util.List;

/**
 * Ordered immutable board layer stackup distinguishing absent physical parameters from calibrated
 * stackup data.
 */
public record LayerStackup(List<LayerSpec> layers) {

  /** Compact constructor enforcing an immutable copy. */
  public LayerStackup {
    layers = List.copyOf(layers);
  }

  /** Returns the total number of layers in this stackup. */
  public int layerCount() {
    return layers.size();
  }

  /** Returns {@code true} when every layer carries an explicit finite Z coordinate. */
  public boolean hasCompleteZ() {
    if (layers.isEmpty()) {
      return false;
    }
    for (int i = 0, n = layers.size(); i < n; i++) {
      if (!layers.get(i).hasZ()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Returns {@code true} when every inter-layer gap carries dielectric thickness and permittivity.
   */
  public boolean hasCompleteDielectric() {
    if (layers.size() < 2) {
      return false;
    }
    for (int i = 0, n = layers.size() - 1; i < n; i++) {
      if (!layers.get(i).hasDielectricBelow()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Returns the vertical span between {@code firstLayer} and {@code lastLayer} in millimeters, or
   * {@code null} if either index is out of range or either layer lacks explicit Z data.
   */
  public Double verticalDistanceMm(int firstLayer, int lastLayer) {
    if (firstLayer < 0
        || lastLayer < 0
        || firstLayer >= layers.size()
        || lastLayer >= layers.size()) {
      return null;
    }
    if (firstLayer == lastLayer) {
      return 0.0;
    }
    Double zA = layers.get(firstLayer).zMm();
    Double zB = layers.get(lastLayer).zMm();
    if (zA == null || zB == null) {
      return null;
    }
    return Math.abs(zB - zA);
  }
}
