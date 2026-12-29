package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads RF values from net-class names and net labels, optionally sets trace widths from impedance,
 * and estimates whether those widths can carry the requested current.
 *
 * <p>Width changes happen only when {@code deriveWidths} is true. Current warnings never widen a
 * trace, because that would change the impedance.
 */
public final class RfBoardSetup {

  private static final String DERIVED_PREFIX = "fr_rf_";

  private RfBoardSetup() {}

  /**
   * Parses RF names and, when requested, applies per-layer widths. Returns one result per net that
   * has at least one RF quantity.
   */
  public static List<RfNetResult> apply(
      RoutingBoard board,
      boolean deriveWidths,
      double temperatureRiseC,
      StackupProfile fallbackProfile,
      boolean automaticNeckdown) {
    if (board == null || board.rules == null) {
      return List.of();
    }
    restorePreviousDerivation(board);
    parseStoredValues(board);
    List<RfNetResult> results = new ArrayList<>();
    Map<String, ClassSummary> classSummaries = new LinkedHashMap<>();
    double rise =
        Double.isFinite(temperatureRiseC) && temperatureRiseC > 0.0 ? temperatureRiseC : 20.0;

    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net == null) {
        continue;
      }
      RfNetSpec spec = net.getEffectiveRfSpec();
      if (spec == null || !spec.hasAnyValue()) {
        continue;
      }
      RfNetResult result =
          applyOneNet(board, net, spec, deriveWidths, rise, fallbackProfile, automaticNeckdown);
      results.add(result);
      ClassSummary summary =
          classSummaries.computeIfAbsent(result.className(), key -> new ClassSummary());
      summary.netCount++;
      summary.warningCount += result.warnings().size();
      if (automaticNeckdown) {
        summary.neckdown = true;
      }
      for (String warning : result.warnings()) {
        FRLogger.warn(warning);
      }
    }

    for (Map.Entry<String, ClassSummary> entry : classSummaries.entrySet()) {
      ClassSummary summary = entry.getValue();
      FRLogger.info(
          "RF class '"
              + entry.getKey()
              + "': "
              + summary.netCount
              + " net(s) with impedance, frequency or current, "
              + summary.warningCount
              + " warning(s).");
      if (summary.neckdown) {
        FRLogger.info(
            "RF class '"
                + entry.getKey()
                + "': automatic neckdown is enabled and can narrow traces near pads.");
      }
    }
    board.rules.setRfNetResults(results);
    return results;
  }

  private static void restorePreviousDerivation(RoutingBoard board) {
    Map<String, int[]> halfWidths = board.rules.getRfOriginalHalfWidths();
    Map<String, boolean[]> activeLayers = board.rules.getRfOriginalActiveLayers();
    if (halfWidths != null) {
      for (int i = 0; i < board.rules.netClasses.count(); i++) {
        NetClass netClass = board.rules.netClasses.get(i);
        if (netClass == null || netClass.isInternalDerivedClass()) {
          continue;
        }
        int[] widths = halfWidths.get(netClass.getName());
        boolean[] layers = activeLayers != null ? activeLayers.get(netClass.getName()) : null;
        if (widths != null) {
          for (int layer = 0; layer < widths.length && layer < netClass.layerCount(); layer++) {
            netClass.setTraceHalfWidth(layer, widths[layer]);
          }
        }
        if (layers != null) {
          for (int layer = 0; layer < layers.length && layer < netClass.layerCount(); layer++) {
            netClass.setActiveRoutingLayer(layer, layers[layer]);
          }
        }
      }
    }
    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net == null || net.getNetClass() == null || !net.getNetClass().isInternalDerivedClass()) {
        continue;
      }
      NetClass original = board.rules.netClasses.get(net.getNetClass().getExportName());
      if (original != null) {
        net.setClass(original);
      }
    }
    List<NetClass> derived = new ArrayList<>();
    for (int i = 0; i < board.rules.netClasses.count(); i++) {
      NetClass netClass = board.rules.netClasses.get(i);
      if (netClass != null && netClass.isInternalDerivedClass()) {
        derived.add(netClass);
      }
    }
    for (NetClass netClass : derived) {
      board.rules.netClasses.remove(netClass);
    }
    board.rules.setRfOriginalHalfWidths(null);
    board.rules.setRfOriginalActiveLayers(null);
  }

  private static void captureOriginalClassState(RoutingBoard board) {
    if (board.rules.getRfOriginalHalfWidths() != null) {
      return;
    }
    Map<String, int[]> halfWidths = new LinkedHashMap<>();
    Map<String, boolean[]> activeLayers = new LinkedHashMap<>();
    for (int i = 0; i < board.rules.netClasses.count(); i++) {
      NetClass netClass = board.rules.netClasses.get(i);
      if (netClass == null || netClass.isInternalDerivedClass()) {
        continue;
      }
      int[] widths = new int[netClass.layerCount()];
      boolean[] layers = new boolean[netClass.layerCount()];
      for (int layer = 0; layer < netClass.layerCount(); layer++) {
        widths[layer] = netClass.getTraceHalfWidth(layer);
        layers[layer] = netClass.isActiveRoutingLayer(layer);
      }
      halfWidths.put(netClass.getName(), widths);
      activeLayers.put(netClass.getName(), layers);
    }
    board.rules.setRfOriginalHalfWidths(halfWidths);
    board.rules.setRfOriginalActiveLayers(activeLayers);
  }

  private static void parseStoredValues(RoutingBoard board) {
    for (int i = 0; i < board.rules.netClasses.count(); i++) {
      NetClass netClass = board.rules.netClasses.get(i);
      if (netClass == null || netClass.isInternalDerivedClass()) {
        continue;
      }
      RfNameParser.ParseResult parsed = RfNameParser.parseClassName(netClass.getName());
      for (String warning : parsed.warnings()) {
        FRLogger.warn(warning);
      }
      netClass.setRfSpec(parsed.spec().hasAnyValue() ? parsed.spec() : null);
    }
    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net == null) {
        continue;
      }
      RfNameParser.ParseResult parsed = RfNameParser.parseNetLabel(net.name);
      for (String warning : parsed.warnings()) {
        FRLogger.warn(warning);
      }
      net.setLabelRfSpec(parsed.spec().hasAnyValue() ? parsed.spec() : null);
    }
  }

  private static RfNetResult applyOneNet(
      RoutingBoard board,
      Net net,
      RfNetSpec spec,
      boolean deriveWidths,
      double temperatureRiseC,
      StackupProfile fallbackProfile,
      boolean automaticNeckdown) {
    List<String> warnings = new ArrayList<>();
    NetClass originalClass = originalClass(board, net);
    String className = originalClass != null ? originalClass.getExportName() : "";
    int layerCount = board.getLayerCount();
    double[] widths = new double[layerCount];
    Double[] achieved = new Double[layerCount];
    Double[] limits = new Double[layerCount];
    Double minimumWidth = null;

    for (int layer = 0; layer < layerCount; layer++) {
      widths[layer] = classWidthUm(board, net, layer);
    }

    boolean differential = isDifferentialNet(board, net);
    if (differential && spec.impedanceOhm() != null) {
      String message =
          "RF net '"
              + net.name
              + "' is a registered differential pair; width stays with the pair logic.";
      warnings.add(message);
    }

    boolean calculated = false;
    if (deriveWidths && spec.impedanceOhm() != null && !differential) {
      calculated =
          deriveWidthsForNet(
              board, net, originalClass, spec, fallbackProfile, widths, achieved, warnings);
    }

    if (spec.currentAmpere() != null) {
      minimumWidth =
          checkCurrent(
              board,
              net,
              spec,
              temperatureRiseC,
              fallbackProfile,
              widths,
              limits,
              calculated,
              warnings);
    }

    if (automaticNeckdown) {
      warnings.add(
          "RF net '"
              + net.name
              + "': automatic neckdown is enabled and can narrow the trace near pads.");
    }

    return new RfNetResult(
        net.name,
        className,
        spec,
        sourceOf(net.getLabelRfSpec(), spec.frequencyHz(), true, false, false),
        sourceOf(net.getLabelRfSpec(), spec.impedanceOhm(), false, true, false),
        sourceOf(net.getLabelRfSpec(), spec.currentAmpere(), false, false, true),
        widths,
        achieved,
        limits,
        minimumWidth,
        warnings);
  }

  private static boolean deriveWidthsForNet(
      RoutingBoard board,
      Net net,
      NetClass originalClass,
      RfNetSpec spec,
      StackupProfile fallbackProfile,
      double[] widths,
      Double[] achieved,
      List<String> warnings) {
    int layerCount = board.getLayerCount();
    boolean[] supported = new boolean[layerCount];
    double[] solvedWidth = new double[layerCount];
    int supportedCount = 0;
    double minWidthUm = minimumTraceWidthUm(board);

    for (int layer = 0; layer < layerCount; layer++) {
      Layer boardLayer = board.layerStructure.layers[layer];
      if (boardLayer == null || !boardLayer.isSignal) {
        continue;
      }
      LayerSolve solve = solveLayer(board, layer, spec.impedanceOhm(), minWidthUm, fallbackProfile);
      if (!solve.supported()) {
        warnings.add(
            "RF net '" + net.name + "' layer " + boardLayer.name + ": " + solve.detail() + ".");
        continue;
      }
      if (!solve.reachable()) {
        warnings.add(
            "RF net '"
                + net.name
                + "' layer "
                + boardLayer.name
                + ": impedance "
                + format(spec.impedanceOhm())
                + " ohm cannot be reached; achievable about "
                + format(solve.achievedOhm())
                + " ohm. Original width kept.");
        return false;
      }
      supported[layer] = true;
      solvedWidth[layer] = solve.widthUm();
      achieved[layer] = solve.achievedOhm();
      supportedCount++;
    }

    if (supportedCount == 0) {
      warnings.add(
          "RF net '"
              + net.name
              + "': no supported signal layer remains for an impedance width. Original width"
              + " kept.");
      return false;
    }

    captureOriginalClassState(board);
    NetClass target = classForNet(board, net, originalClass, spec);
    for (int layer = 0; layer < layerCount; layer++) {
      Layer boardLayer = board.layerStructure.layers[layer];
      if (boardLayer == null || !boardLayer.isSignal) {
        continue;
      }
      if (supported[layer]) {
        double oldWidth = classWidthUm(board, net, layer);
        int half = halfWidthBoard(board, solvedWidth[layer]);
        target.setTraceHalfWidth(layer, half);
        widths[layer] = solvedWidth[layer];
        FRLogger.info(
            "RF net '"
                + net.name
                + "' layer "
                + boardLayer.name
                + ": width "
                + format(oldWidth)
                + " um -> "
                + format(solvedWidth[layer])
                + " um for "
                + format(spec.impedanceOhm())
                + " ohm.");
      } else if (supportedCount > 0) {
        target.setActiveRoutingLayer(layer, false);
        FRLogger.info(
            "RF net '"
                + net.name
                + "' will not be routed on "
                + boardLayer.name
                + " because that layer has no supported impedance formula.");
      }
    }
    net.setClass(target);
    return true;
  }

  private static Double checkCurrent(
      RoutingBoard board,
      Net net,
      RfNetSpec spec,
      double temperatureRiseC,
      StackupProfile fallbackProfile,
      double[] widths,
      Double[] limits,
      boolean calculated,
      List<String> warnings) {
    Double minimum = null;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      Layer boardLayer = board.layerStructure.layers[layer];
      if (boardLayer == null || !boardLayer.isSignal) {
        continue;
      }
      if (calculated
          && net.getNetClass() != null
          && !net.getNetClass().isActiveRoutingLayer(layer)) {
        continue;
      }
      double copperUm = copperThicknessUm(board, layer, fallbackProfile);
      double widthUm = calculated ? widths[layer] : classWidthUm(board, net, layer);
      RfCurrentEstimator.Estimate estimate =
          RfCurrentEstimator.estimate(
              widthUm, copperUm, spec.frequencyHz(), temperatureRiseC, spec.currentAmpere());
      limits[layer] = estimate.rfLimitAmpere();
      if (estimate.minimumWidthUm() != null) {
        minimum =
            minimum == null
                ? estimate.minimumWidthUm()
                : Math.max(minimum, estimate.minimumWidthUm());
      }
      if (estimate.minimumWidthUm() != null && estimate.minimumWidthUm() > widthUm + 1.0e-6) {
        String className = net.getNetClass() != null ? net.getNetClass().getExportName() : "";
        warnings.add(
            "RF net '"
                + net.name
                + "' class '"
                + className
                + "' layer "
                + boardLayer.name
                + ": impedance width "
                + format(widthUm)
                + " um, current needs about "
                + format(estimate.minimumWidthUm())
                + " um, estimated limit "
                + format(estimate.rfLimitAmpere())
                + " A. This is an estimate. Consider a thicker dielectric, thicker copper or"
                + " another layer. The trace is not widened, because that would change the"
                + " impedance. "
                + estimate.detail()
                + ".");
      }
    }
    return minimum;
  }

  private static LayerSolve solveLayer(
      RoutingBoard board,
      int layer,
      double impedanceOhm,
      double minWidthUm,
      StackupProfile fallbackProfile) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    StackupProfile profile = null;
    String detail = "no microstrip profile";
    if (physical != null && physical.isPresent()) {
      String layerName = board.layerStructure.layers[layer].name;
      BoardPhysicalStackup.LayerProfile layerProfile = physical.profileForLayer(layerName);
      if (layerProfile.kind() == BoardPhysicalStackup.LineKind.MICROSTRIP
          && layerProfile.profile() != null) {
        profile = layerProfile.profile();
      } else {
        detail = layerProfile.detail();
      }
    } else if (isOuterSignalLayer(board, layer) && fallbackProfile != null) {
      profile = fallbackProfile;
    } else {
      detail = "inner layer has no supported impedance formula";
    }
    if (profile == null) {
      return new LayerSolve(false, false, 0.0, 0.0, detail);
    }
    ImpedanceSolver.SolvedGeometry solved =
        ImpedanceSolver.solveSingleEnded(impedanceOhm, profile, minWidthUm);
    if (!solved.targetReachable()) {
      boolean minBlocked =
          solved.clampedToDrc()
              || (minWidthUm > 0.0 && solved.traceWidthUm() <= minWidthUm + 1.0e-6);
      String reason =
          minBlocked
              ? "board minimum trace width prevents the target impedance"
              : "target impedance is outside the solver range";
      return new LayerSolve(true, false, solved.traceWidthUm(), solved.achievedOhms(), reason);
    }
    if (solved.traceWidthUm() + 1.0e-6 < minWidthUm) {
      return new LayerSolve(
          true,
          false,
          solved.traceWidthUm(),
          solved.achievedOhms(),
          "board minimum trace width prevents the target impedance");
    }
    return new LayerSolve(true, true, solved.traceWidthUm(), solved.achievedOhms(), "ok");
  }

  private static NetClass classForNet(
      RoutingBoard board, Net net, NetClass originalClass, RfNetSpec spec) {
    RfNetSpec classSpec = originalClass != null ? originalClass.getRfSpec() : null;
    boolean same =
        classSpec != null
            && equal(classSpec.frequencyHz(), spec.frequencyHz())
            && equal(classSpec.impedanceOhm(), spec.impedanceOhm())
            && equal(classSpec.currentAmpere(), spec.currentAmpere());
    boolean pairSharesClass = classHasDifferentialNet(board, originalClass);
    if ((same && !pairSharesClass) || originalClass == null) {
      return originalClass != null ? originalClass : net.getNetClass();
    }
    String derivedName = DERIVED_PREFIX + net.netNumber;
    NetClass existing = board.rules.netClasses.get(derivedName);
    if (existing != null) {
      return existing;
    }
    NetClass derived =
        board.rules.netClasses.append(
            derivedName, board.rules.getLayerStructure(), board.rules.clearanceMatrix, false);
    derived.copySettingsFrom(originalClass);
    derived.setExportName(originalClass.getExportName());
    derived.setRfSpec(spec);
    return derived;
  }

  private static boolean classHasDifferentialNet(RoutingBoard board, NetClass netClass) {
    if (netClass == null) {
      return false;
    }
    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net != null && net.getNetClass() == netClass && isDifferentialNet(board, net)) {
        return true;
      }
    }
    return false;
  }

  private static NetClass originalClass(RoutingBoard board, Net net) {
    NetClass current = net.getNetClass();
    if (current == null) {
      return board.rules.getDefaultNetClass();
    }
    if (!current.isInternalDerivedClass()) {
      return current;
    }
    NetClass exported = board.rules.netClasses.get(current.getExportName());
    return exported != null ? exported : current;
  }

  private static boolean isDifferentialNet(RoutingBoard board, Net net) {
    if (board.rules.differentialPairs == null) {
      return false;
    }
    for (DifferentialPair pair : board.rules.differentialPairs.all()) {
      if (pair.positiveNet() == net || pair.negativeNet() == net) {
        return true;
      }
      if (pair.positiveNet() != null
          && pair.negativeNet() != null
          && (pair.positiveNet().netNumber == net.netNumber
              || pair.negativeNet().netNumber == net.netNumber)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isOuterSignalLayer(RoutingBoard board, int layer) {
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
    return layer == first || layer == last;
  }

  private static double copperThicknessUm(
      RoutingBoard board, int layer, StackupProfile fallbackProfile) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    if (physical != null) {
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

  private static double classWidthUm(RoutingBoard board, Net net, int layer) {
    int half = net.getNetClass() != null ? net.getNetClass().getTraceHalfWidth(layer) : 0;
    return PhysicalLengthUnits.boardToMm(2.0 * half, board.communication) * 1000.0;
  }

  private static double minimumTraceWidthUm(RoutingBoard board) {
    int half = board.rules.getMinAllowedTraceHalfWidth();
    if (half <= 0) {
      return 0.0;
    }
    return PhysicalLengthUnits.boardToMm(2.0 * half, board.communication) * 1000.0;
  }

  private static int halfWidthBoard(RoutingBoard board, double widthUm) {
    double full = board.communication.physicalToBoard(widthUm, Unit.UM);
    return Math.max(1, (int) Math.round(full / 2.0));
  }

  private static String sourceOf(
      RfNetSpec label, Double effective, boolean frequency, boolean impedance, boolean current) {
    if (effective == null) {
      return "none";
    }
    if (label != null) {
      Double labelValue =
          frequency
              ? label.frequencyHz()
              : impedance ? label.impedanceOhm() : current ? label.currentAmpere() : null;
      if (labelValue != null) {
        return "label";
      }
    }
    return "class";
  }

  private static boolean equal(Double left, Double right) {
    if (left == null || right == null) {
      return left == null && right == null;
    }
    return Math.abs(left - right) <= 1.0e-9;
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }

  private record LayerSolve(
      boolean supported, boolean reachable, double widthUm, double achievedOhm, String detail) {}

  private static final class ClassSummary {
    private int netCount;
    private int warningCount;
    private boolean neckdown;
  }
}
