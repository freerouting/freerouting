package app.freerouting.board.model.structure;

import java.io.Serializable;

/** Describes the structure of a board layer. */
public class Layer implements Serializable {

  private static final long serialVersionUID = 3108538657111497055L;

  /** The name of the layer. */
  public final String name;

  /**
   * True, if this is a signal layer, which can be used for routing. Otherwise, it may be for
   * example a power ground layer.
   */
  public final boolean isSignal;

  /**
   * Optional Z position of this layer in millimeters from the top of the board, or {@code null} if
   * unknown.
   */
  public final Double zMm;

  /** Creates a new instance of Layer with an unknown Z position. */
  public Layer(String name, boolean isSignal) {
    this(name, isSignal, null);
  }

  /** Creates a new instance of Layer with an optional Z position in millimeters. */
  public Layer(String name, boolean isSignal, Double zMm) {
    if (zMm != null && !Double.isFinite(zMm)) {
      throw new IllegalArgumentException("Layer Z position must be finite, got: " + zMm);
    }
    this.name = name;
    this.isSignal = isSignal;
    this.zMm = zMm;
  }

  @Override
  public String toString() {
    return name;
  }
}
