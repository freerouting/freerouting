package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * Decides whether an RF width may use the conductor-backed coplanar formula, and solves that width.
 * The formula is used only when a ground zone on the signal layer belongs to the same net as the
 * reference plane.
 */
final class RfGroundBesideTrace {

  private RfGroundBesideTrace() {}

  /** One layer decision. {@code used} is true when the coplanar width was solved. */
  record Decision(
      boolean used,
      double widthUm,
      double gapUm,
      double impedanceOhm,
      double microstripWidthUm,
      String detail) {}

  static boolean ignore(String setting) {
    return setting != null && "ignore".equalsIgnoreCase(setting.trim());
  }

  static Decision decide(
      RoutingBoard board,
      Net net,
      int layer,
      double targetOhm,
      double minWidthUm,
      StackupProfile profile,
      String setting) {
    if (ignore(setting) || board == null || net == null || profile == null) {
      return unused("ignore");
    }
    RfKiCadFillClearance.Inputs inputs = board.rules.getRfKiCadFillClearance();
    if (inputs == null || !inputs.zonesRead()) {
      return unused("KiCad fill clearance is not known");
    }
    RfKiCadFillClearance.Resolved resolved =
        RfKiCadFillClearance.smallestToZone(new BoardView(board), inputs, net, layer);
    if (resolved == null || resolved.zoneNet() == null || resolved.zoneNet().isBlank()) {
      return unused("no ground zone on this layer");
    }
    String referenceNet = referencePlaneNet(board, layer, inputs);
    if (referenceNet == null) {
      return unused("reference plane net cannot be determined");
    }
    if (!referenceNet.equals(resolved.zoneNet())) {
      return unused("zone net differs from the reference plane");
    }
    double gapUm = resolved.clearanceMm() * 1000.0;
    double height = profile.dielectricHeightUm();
    double thickness = profile.copperThicknessUm();
    double er = profile.er();
    ImpedanceSolver.SolvedGeometry microstrip =
        ImpedanceSolver.solveSingleEnded(targetOhm, profile, minWidthUm);
    double microstripWidth = microstrip.traceWidthUm();
    OptionalDouble solved =
        CoplanarWaveguideSolver.widthForImpedance(
            targetOhm, gapUm, height, er, thickness, Math.max(25.0, minWidthUm), 20000.0);
    if (solved.isEmpty()) {
      OptionalDouble probe =
          CoplanarWaveguideSolver.impedanceOhm(
              Math.max(25.0, minWidthUm), gapUm, height, er, thickness);
      if (probe.isEmpty()) {
        return unused("the corrected gap is not clearly positive");
      }
      return new Decision(
          false,
          microstripWidth,
          gapUm,
          targetOhm,
          microstripWidth,
          "target impedance cannot be reached with ground beside the trace");
    }
    double width = Math.round(solved.getAsDouble() * 10.0) / 10.0;
    if (width + 1.0e-6 < minWidthUm) {
      return new Decision(
          false,
          microstripWidth,
          gapUm,
          targetOhm,
          microstripWidth,
          "board minimum trace width prevents the coplanar width");
    }
    OptionalDouble achieved =
        CoplanarWaveguideSolver.impedanceOhm(width, gapUm, height, er, thickness);
    String detail = resolved.knownParts();
    if (!resolved.complete()) {
      detail = "Only part of the clearance is known. " + detail;
    }
    return new Decision(true, width, gapUm, achieved.orElse(targetOhm), microstripWidth, detail);
  }

  /**
   * Smallest zone clearance at which the coplanar width is within 2 percent of the microstrip
   * width. Empty when that clearance cannot be found.
   */
  static OptionalDouble suggestedClearanceUm(
      double targetOhm, StackupProfile profile, double minWidthUm, double microstripWidthUm) {
    if (profile == null || !(microstripWidthUm > 0.0)) {
      return OptionalDouble.empty();
    }
    double height = profile.dielectricHeightUm();
    double start = Math.max(10.0, 0.25 * height);
    double limit = Math.max(8.0 * height, start + 10.0);
    Double found = null;
    for (double gap = start; gap <= limit; gap += Math.max(5.0, height / 40.0)) {
      OptionalDouble width =
          CoplanarWaveguideSolver.widthForImpedance(
              targetOhm,
              gap,
              height,
              profile.er(),
              profile.copperThicknessUm(),
              Math.max(25.0, minWidthUm),
              20000.0);
      if (width.isPresent()
          && Math.abs(width.getAsDouble() - microstripWidthUm) / microstripWidthUm <= 0.02) {
        found = gap;
        break;
      }
    }
    return found == null ? OptionalDouble.empty() : OptionalDouble.of(found);
  }

  static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }

  private static Decision unused(String detail) {
    return new Decision(false, 0.0, 0.0, 0.0, 0.0, detail);
  }

  private static String referencePlaneNet(
      RoutingBoard board, int layer, RfKiCadFillClearance.Inputs inputs) {
    int reference = referenceLayer(board, layer);
    if (reference < 0) {
      return null;
    }
    String boardLayer = board.layerStructure.layers[reference].name;
    String canonical = inputs.canonicalByBoardLayer().get(boardLayer);
    Set<String> nets = new LinkedHashSet<>();
    for (RfKiCadFillClearance.Zone zone : inputs.zones()) {
      if (zone.isOnLayer(boardLayer, canonical) && !zone.netName().isBlank()) {
        nets.add(zone.netName());
      }
    }
    for (Item item : board.getItems()) {
      if (item instanceof ConductionArea
          && item.firstLayer() <= reference
          && item.lastLayer() >= reference
          && item.netCount() > 0) {
        Net net = board.rules.nets.get(item.getNetNumber(0));
        if (net != null) {
          nets.add(net.name);
        }
      }
    }
    return nets.size() == 1 ? nets.iterator().next() : null;
  }

  private static int referenceLayer(RoutingBoard board, int layer) {
    int first = -1;
    int last = -1;
    for (int i = 0; i < board.getLayerCount(); i++) {
      if (board.layerStructure.layers[i] != null && board.layerStructure.layers[i].isSignal) {
        if (first < 0) {
          first = i;
        }
        last = i;
      }
    }
    if (layer == first && layer + 1 < board.getLayerCount()) {
      return layer + 1;
    }
    if (layer == last && layer - 1 >= 0) {
      return layer - 1;
    }
    return -1;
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
