package app.freerouting.rules;

import app.freerouting.core.library.Padstack;
import java.util.Objects;

/**
 * Classification of via layer spans relative to a board's layer stack.
 *
 * <p>Designed as the shared span taxonomy across rules, routing, scoring, and UI so partial-span
 * via types (buried, blind, and future microvia rules) share uniform classification logic.
 */
public enum ViaKind {
  /** Connects both outer layers ({@code firstLayer <= 0 && lastLayer >= layerCount - 1}). */
  THROUGH_HOLE,
  /** Connects exactly one outer layer to one or more inner layers. */
  BLIND,
  /** Connects only inner layers ({@code 0 < firstLayer && lastLayer < layerCount - 1}). */
  BURIED,
  /**
   * Laser-drilled HDI via spanning adjacent layers ({@code toLayer - fromLayer == 1}) marked
   * explicitly as a microvia on its {@link Padstack}.
   */
  MICROVIA;

  /**
   * Classifies a via span {@code [firstLayer, lastLayer]} on a board with {@code layerCount}
   * layers.
   */
  public static ViaKind classify(int firstLayer, int lastLayer, int layerCount) {
    if (layerCount <= 1) {
      return THROUGH_HOLE;
    }
    boolean touchesTop = firstLayer <= 0;
    boolean touchesBottom = lastLayer >= layerCount - 1;
    if (touchesTop && touchesBottom) {
      return THROUGH_HOLE;
    }
    if (touchesTop || touchesBottom) {
      return BLIND;
    }
    return BURIED;
  }

  /** Classifies a {@link Padstack}'s layer span against its {@link Padstack#boardLayerCount()}. */
  public static ViaKind classify(Padstack padstack) {
    Objects.requireNonNull(padstack, "padstack must not be null");
    if (padstack.isMicrovia() && padstack.toLayer() - padstack.fromLayer() == 1) {
      return MICROVIA;
    }
    return classify(padstack.fromLayer(), padstack.toLayer(), padstack.boardLayerCount());
  }

  /**
   * Returns whether this via kind is permitted on a board with {@code layerCount} layers under the
   * supplied blind and buried via policy flags (microvias default to allowed on 3+ layers).
   */
  public boolean isAllowed(boolean blindViasAllowed, boolean buriedViasAllowed, int layerCount) {
    return isAllowed(new ViaPolicy(blindViasAllowed, buriedViasAllowed, true, false, layerCount));
  }

  /** Returns whether this via kind is permitted under {@code policy}. */
  public boolean isAllowed(ViaPolicy policy) {
    Objects.requireNonNull(policy, "policy must not be null");
    return switch (this) {
      case THROUGH_HOLE -> true;
      case BLIND -> policy.blindViasAllowed() && policy.layerCount() >= 3;
      case BURIED -> policy.buriedViasAllowed() && policy.layerCount() >= 4;
      case MICROVIA -> policy.microviasAllowed() && policy.layerCount() >= 3;
    };
  }
}
