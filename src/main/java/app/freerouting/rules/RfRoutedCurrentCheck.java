package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.logger.FRLogger;
import java.util.Locale;

/**
 * After routing, checks the narrowest routed width of each RF net that has a known current. A short
 * narrow part is cooled by its surroundings, so the estimate is cautious. Neckdown is not changed.
 */
public final class RfRoutedCurrentCheck {

  private RfRoutedCurrentCheck() {}

  /** One narrowest routed width and the current limit estimated from it. */
  public record Result(
      String netName, double narrowestWidthUm, String layerName, double limitAmpere) {}

  /** Logs a warning for each RF net whose narrowest routed width cannot carry its current. */
  public static void report(
      RoutingBoard board, double temperatureRiseC, StackupProfile fallbackProfile) {
    if (board == null || board.rules == null) {
      return;
    }
    double rise =
        Double.isFinite(temperatureRiseC) && temperatureRiseC > 0.0 ? temperatureRiseC : 20.0;
    for (RfNetResult result : board.rules.getRfNetResults()) {
      if (result.currentAmpere() == null) {
        continue;
      }
      Result routed = narrowest(board, result, rise, fallbackProfile);
      if (routed == null) {
        continue;
      }
      if (routed.limitAmpere() + 1.0e-9 >= result.currentAmpere()) {
        continue;
      }
      String message =
          "RF net '"
              + result.netName()
              + "': narrowest routed width "
              + format(routed.narrowestWidthUm())
              + " um on "
              + routed.layerName()
              + ", estimated limit "
              + format(routed.limitAmpere())
              + " A, requested "
              + format(result.currentAmpere())
              + " A. A short narrow part is cooled by its surroundings, so this is a cautious"
              + " estimate. The neckdown is not changed.";
      FRLogger.warn(message);
    }
  }

  /** Narrowest routed trace of {@code result}, or {@code null} when the net has no trace. */
  public static Result narrowest(
      RoutingBoard board,
      RfNetResult result,
      double temperatureRiseC,
      StackupProfile fallbackProfile) {
    Net net = board.rules.nets.get(result.netName(), 1);
    if (net == null) {
      return null;
    }
    double narrowest = Double.POSITIVE_INFINITY;
    int narrowLayer = -1;
    for (Trace trace : board.getTraces()) {
      if (!trace.containsNet(net.netNumber) || trace.getHalfWidth() <= 0) {
        continue;
      }
      double widthUm =
          PhysicalLengthUnits.boardToMm(2.0 * trace.getHalfWidth(), board.communication) * 1000.0;
      if (widthUm < narrowest) {
        narrowest = widthUm;
        narrowLayer = trace.getLayer();
      }
    }
    if (narrowLayer < 0) {
      return null;
    }
    Layer layer = board.layerStructure.layers[narrowLayer];
    double copperUm = copperThicknessUm(board, narrowLayer, fallbackProfile);
    RfCurrentEstimator.Estimate estimate =
        RfCurrentEstimator.estimate(
            narrowest,
            copperUm,
            result.spec() != null ? result.spec().frequencyHz() : null,
            temperatureRiseC,
            result.currentAmpere());
    return new Result(
        result.netName(), narrowest, layer != null ? layer.name : "", estimate.rfLimitAmpere());
  }

  private static double copperThicknessUm(
      RoutingBoard board, int layer, StackupProfile fallbackProfile) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    if (physical != null && board.layerStructure.layers[layer] != null) {
      String name = board.layerStructure.layers[layer].name;
      for (BoardPhysicalStackup.CopperLayer copper : physical.copperLayers()) {
        if (name.equals(copper.name()) && copper.thicknessUm() > 0.0) {
          return copper.thicknessUm();
        }
      }
    }
    if (fallbackProfile != null) {
      return fallbackProfile.copperThicknessUm();
    }
    return BoardPhysicalStackup.DEFAULT_COPPER_THICKNESS_UM;
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }
}
