package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.logger.FRLogger;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Warns when KiCad will fill ground copper closer to an RF trace than twice the dielectric height.
 * The impedance formula ignores that copper.
 */
final class RfGroundCopperWarning {

  private RfGroundCopperWarning() {}

  static void report(
      RoutingBoard board,
      Map<Integer, List<String>> warnings,
      StackupProfile fallbackProfile,
      boolean logMessages,
      java.util.Set<String> skipLayers) {
    RfKiCadFillClearance.Inputs inputs = board.rules.getRfKiCadFillClearance();
    RfKiCadFillClearance.RoutingView view = new BoardView(board);
    for (int netNumber = 1; netNumber <= board.rules.nets.maxNetNumber(); netNumber++) {
      Net net = board.rules.nets.get(netNumber);
      if (net == null || !warnings.containsKey(netNumber)) {
        continue;
      }
      for (int layer = 0; layer < board.getLayerCount(); layer++) {
        if (board.layerStructure.layers[layer] == null
            || !board.layerStructure.layers[layer].isSignal) {
          continue;
        }
        if (skipLayers != null && skipLayers.contains(netNumber + ":" + layer)) {
          continue;
        }
        Double heightMm = dielectricHeightMm(board, layer, fallbackProfile);
        if (heightMm == null) {
          continue;
        }
        RfKiCadFillClearance.Resolved resolved =
            RfKiCadFillClearance.smallestToZone(view, inputs, net, layer);
        if (resolved == null) {
          continue;
        }
        if (resolved.clearanceMm() + 1.0e-9 >= 2.0 * heightMm) {
          continue;
        }
        String zone =
            resolved.zoneNet() == null || resolved.zoneNet().isBlank()
                ? "another net"
                : "zone net " + resolved.zoneNet();
        String message =
            "RF net '"
                + net.name
                + "' layer "
                + board.layerStructure.layers[layer].name
                + ": KiCad fill clearance "
                + format(resolved.clearanceMm())
                + " mm to "
                + zone
                + " is less than twice the dielectric height "
                + format(heightMm)
                + " mm. Nearby ground copper on the same layer then lowers the impedance. The"
                + " impedance formula ignores that copper. "
                + resolved.knownParts();
        warnings.get(netNumber).add(message);
        if (logMessages) {
          FRLogger.warn(message);
        }
      }
    }
  }

  private static Double dielectricHeightMm(
      RoutingBoard board, int layer, StackupProfile fallbackProfile) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    if (physical != null && physical.isPresent()) {
      BoardPhysicalStackup.LayerProfile profile =
          physical.profileForLayer(board.layerStructure.layers[layer].name);
      if (profile.profile() != null) {
        return profile.profile().dielectricHeightUm() / 1000.0;
      }
    }
    if (fallbackProfile != null && RfVoltageClearance.isOuterSignalLayer(board, layer)) {
      return fallbackProfile.dielectricHeightUm() / 1000.0;
    }
    return null;
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }

  private record BoardView(RoutingBoard board) implements RfKiCadFillClearance.RoutingView {
    @Override
    public String layerName(int layer) {
      return board.layerStructure.layers[layer] != null
          ? board.layerStructure.layers[layer].name
          : "";
    }

    @Override
    public boolean isOuterSignalLayer(int layer) {
      return RfVoltageClearance.isOuterSignalLayer(board, layer);
    }

    @Override
    public double clearanceMm(int firstClass, int secondClass, int layer) {
      return PhysicalLengthUnits.boardToMm(
          board.rules.clearanceMatrix.getValue(firstClass, secondClass, layer, false),
          board.communication);
    }

    @Override
    public Net netByName(String name) {
      return board.rules.nets.get(name, 1);
    }

    @Override
    public Net netByNumber(int netNumber) {
      return board.rules.nets.get(netNumber);
    }

    @Override
    public int maxNetNumber() {
      return board.rules.nets.maxNetNumber();
    }
  }
}
