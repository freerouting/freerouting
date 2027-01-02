package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
    return apply(
        board,
        deriveWidths,
        temperatureRiseC,
        fallbackProfile,
        automaticNeckdown,
        false,
        "none",
        1.0,
        "ignore");
  }

  /**
   * Parses RF names and, when requested, applies per-layer widths and voltage clearance. Returns
   * one result per net that has at least one RF quantity.
   */
  public static List<RfNetResult> apply(
      RoutingBoard board,
      boolean deriveWidths,
      double temperatureRiseC,
      StackupProfile fallbackProfile,
      boolean automaticNeckdown,
      boolean applyVoltageClearance,
      String outerLayerCoating,
      double voltageClearanceFactor) {
    return apply(
        board,
        deriveWidths,
        temperatureRiseC,
        fallbackProfile,
        automaticNeckdown,
        applyVoltageClearance,
        outerLayerCoating,
        voltageClearanceFactor,
        "ignore");
  }

  /**
   * Parses RF names and, when requested, applies per-layer widths and voltage clearance. {@code
   * groundBesideTrace} is {@code ignore} or {@code auto}. Returns one result per net that has at
   * least one RF quantity.
   */
  public static List<RfNetResult> apply(
      RoutingBoard board,
      boolean deriveWidths,
      double temperatureRiseC,
      StackupProfile fallbackProfile,
      boolean automaticNeckdown,
      boolean applyVoltageClearance,
      String outerLayerCoating,
      double voltageClearanceFactor,
      String groundBesideTrace) {
    if (board == null || board.rules == null) {
      return List.of();
    }
    RfVoltageClearance.restore(board);
    restorePreviousDerivation(board);
    parseStoredValues(board);
    List<RfNetResult> results = new ArrayList<>();
    Set<String> coplanarLayers = new LinkedHashSet<>();
    Map<String, ClassSummary> classSummaries = new LinkedHashMap<>();
    Map<Integer, Double> peakVoltageByNet = new LinkedHashMap<>();
    double rise =
        Double.isFinite(temperatureRiseC) && temperatureRiseC > 0.0 ? temperatureRiseC : 20.0;
    boolean loggedEnvelope = false;
    Map<Integer, RfVoltageClearance.NetReport> clearanceReports = Map.of();
    if (applyVoltageClearance) {
      peakVoltageByNet.putAll(peakVoltages(board));
      if (!peakVoltageByNet.isEmpty()) {
        Ipc2221Spacing.OuterCoating coating = coatingOf(board, outerLayerCoating);
        double factor =
            Double.isFinite(voltageClearanceFactor) && voltageClearanceFactor >= 1.0
                ? voltageClearanceFactor
                : 1.0;
        if (voltageClearanceFactor < 1.0) {
          logWarn(board, "router.rf.voltage_clearance_factor is below 1; 1.0 is used.");
        }
        clearanceReports =
            RfVoltageClearance.apply(board, peakVoltageByNet, coating, factor, fallbackProfile);
      }
    }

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
          applyOneNet(
              board,
              net,
              spec,
              deriveWidths,
              rise,
              fallbackProfile,
              automaticNeckdown,
              groundBesideTrace,
              applyVoltageClearance,
              coplanarLayers);
      if (result.peakVoltageVolt() != null) {
        peakVoltageByNet.put(net.netNumber, result.peakVoltageVolt());
      }
      if (!loggedEnvelope && spec.powerWatt() != null) {
        logInfo(
            board,
            "Amplitude-modulated signals and SSB have a higher peak envelope power than the"
                + " average power. Enter the peak voltage yourself for those signals.");
        loggedEnvelope = true;
      }
      results.add(result);
      ClassSummary summary =
          classSummaries.computeIfAbsent(result.className(), key -> new ClassSummary());
      summary.netCount++;
      summary.warningCount += result.warnings().size();
      if (automaticNeckdown) {
        summary.neckdown = true;
      }
      for (String warning : result.warnings()) {
        logWarn(board, warning);
      }
    }

    for (Map.Entry<String, ClassSummary> entry : classSummaries.entrySet()) {
      ClassSummary summary = entry.getValue();
      logInfo(
          board,
          "RF class '"
              + entry.getKey()
              + "': "
              + summary.netCount
              + " net(s) with impedance, frequency or current, "
              + summary.warningCount
              + " warning(s).");
      if (summary.neckdown) {
        logInfo(
            board,
            "RF class '"
                + entry.getKey()
                + "': automatic neckdown is enabled and can narrow traces near pads.");
      }
    }
    Map<Integer, List<String>> groundWarnings = new LinkedHashMap<>();
    for (RfNetResult result : results) {
      if (!widthWasCalculated(result)) {
        continue;
      }
      Net net = board.rules.nets.get(result.netName(), 1);
      if (net != null) {
        groundWarnings.put(net.netNumber, new ArrayList<>(result.warnings()));
      }
    }
    if (!groundWarnings.isEmpty()) {
      RfGroundCopperWarning.report(
          board, groundWarnings, fallbackProfile, board.rules.isRfSetupLogging(), coplanarLayers);
      results = withGroundWarnings(results, board, groundWarnings);
    }
    if (applyVoltageClearance && !clearanceReports.isEmpty()) {
      results = withClearanceReports(results, board, clearanceReports);
    } else {
      results = withReportedSpacing(results, board, outerLayerCoating, voltageClearanceFactor);
    }
    board.rules.setRfNetResults(results);
    return results;
  }

  private static boolean widthWasCalculated(RfNetResult result) {
    if (result.achievedOhmByLayer() == null) {
      return false;
    }
    for (Double achieved : result.achievedOhmByLayer()) {
      if (achieved != null) {
        return true;
      }
    }
    return false;
  }

  private static List<RfNetResult> withGroundWarnings(
      List<RfNetResult> results, RoutingBoard board, Map<Integer, List<String>> groundWarnings) {
    List<RfNetResult> updated = new ArrayList<>();
    for (RfNetResult result : results) {
      Net net = board.rules.nets.get(result.netName(), 1);
      List<String> warnings = net != null ? groundWarnings.get(net.netNumber) : null;
      if (warnings == null) {
        updated.add(result);
      } else {
        updated.add(
            copyResult(
                result,
                result.requiredSpacingMmByLayer(),
                result.clearanceUsedMmByLayer(),
                warnings));
      }
    }
    return updated;
  }

  private static Ipc2221Spacing.OuterCoating coatingOf(
      RoutingBoard board, String outerLayerCoating) {
    if (outerLayerCoating != null && outerLayerCoating.equalsIgnoreCase("polymer")) {
      return Ipc2221Spacing.OuterCoating.POLYMER;
    }
    if (outerLayerCoating != null
        && !outerLayerCoating.isBlank()
        && !outerLayerCoating.equalsIgnoreCase("none")) {
      logWarn(
          board,
          "router.rf.outer_layer_coating '"
              + outerLayerCoating
              + "' is not none or polymer; none is used. Ordinary solder mask is not a permanent"
              + " polymer coating.");
    }
    return Ipc2221Spacing.OuterCoating.NONE;
  }

  private static List<RfNetResult> withClearanceReports(
      List<RfNetResult> results,
      RoutingBoard board,
      Map<Integer, RfVoltageClearance.NetReport> reports) {
    List<RfNetResult> updated = new ArrayList<>();
    for (RfNetResult result : results) {
      Net net = board.rules.nets.get(result.netName(), 1);
      RfVoltageClearance.NetReport report = net != null ? reports.get(net.netNumber) : null;
      if (report == null) {
        updated.add(result);
        continue;
      }
      List<String> warnings = new ArrayList<>(result.warnings());
      warnings.addAll(report.warnings());
      updated.add(
          copyResult(
              result,
              report.requiredSpacingMmByLayer(),
              report.clearanceUsedMmByLayer(),
              warnings));
    }
    return updated;
  }

  private static List<RfNetResult> withReportedSpacing(
      List<RfNetResult> results,
      RoutingBoard board,
      String outerLayerCoating,
      double voltageClearanceFactor) {
    Ipc2221Spacing.OuterCoating coating = coatingOf(board, outerLayerCoating);
    double factor =
        Double.isFinite(voltageClearanceFactor) && voltageClearanceFactor >= 1.0
            ? voltageClearanceFactor
            : 1.0;
    List<RfNetResult> updated = new ArrayList<>();
    boolean loggedSafety = false;
    for (RfNetResult result : results) {
      if (result.peakVoltageVolt() == null) {
        updated.add(result);
        continue;
      }
      if (!loggedSafety) {
        logInfo(
            board,
            "The IPC-2221B spacing table is meant for DC and low frequency. Breakdown can happen"
                + " at a lower voltage at RF. This is not a safety certification.");
        logInfo(
            board,
            "Voltage through the dielectric between layers is not checked. Parallel vias, GCPW,"
                + " via fencing, creepage along slots and a stripline solver are not part of this"
                + " step.");
        logInfo(
            board,
            "Between an RF net and an ordinary net, the ordinary net's voltage is unknown and is"
                + " taken as zero. Between two RF nets, the peak voltages are added.");
        loggedSafety = true;
      }
      int layerCount = board.getLayerCount();
      Double[] required = new Double[layerCount];
      Double[] used = new Double[layerCount];
      Net net = board.rules.nets.get(result.netName(), 1);
      int clearanceClass =
          net != null && net.getNetClass() != null ? net.getNetClass().getTraceClearanceClass() : 1;
      for (int layer = 0; layer < layerCount; layer++) {
        required[layer] =
            RfVoltageClearance.requiredSpacingMm(
                board, layer, result.peakVoltageVolt(), coating, factor);
        used[layer] =
            PhysicalLengthUnits.boardToMm(
                board.rules.clearanceMatrix.getValue(clearanceClass, clearanceClass, layer, false),
                board.communication);
      }
      updated.add(copyResult(result, required, used, result.warnings()));
    }
    return updated;
  }

  private static RfNetResult copyResult(
      RfNetResult result, Double[] required, Double[] used, List<String> warnings) {
    return new RfNetResult(
        result.netName(),
        result.className(),
        result.spec(),
        result.frequencySource(),
        result.impedanceSource(),
        result.currentSource(),
        result.powerSource(),
        result.swrSource(),
        result.voltageSource(),
        result.currentAmpere(),
        result.peakVoltageVolt(),
        result.widthUmByLayer(),
        result.achievedOhmByLayer(),
        result.currentLimitAmpereByLayer(),
        result.minimumWidthForCurrentUm(),
        required,
        used,
        result.coplanarByLayer(),
        warnings);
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
        logWarn(board, warning);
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
        logWarn(board, warning);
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
      boolean automaticNeckdown,
      String groundBesideTrace,
      boolean applyVoltageClearance,
      Set<String> coplanarLayers) {
    List<String> warnings = new ArrayList<>();
    NetClass originalClass = originalClass(board, net);
    String className = originalClass != null ? originalClass.getExportName() : "";
    int layerCount = board.getLayerCount();
    double[] widths = new double[layerCount];
    Double[] achieved = new Double[layerCount];
    Double[] limits = new Double[layerCount];
    boolean[] coplanar = new boolean[layerCount];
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
              board,
              net,
              originalClass,
              spec,
              fallbackProfile,
              widths,
              achieved,
              warnings,
              groundBesideTrace,
              applyVoltageClearance,
              coplanarLayers,
              coplanar);
    }

    RfLineCalculator.Result electrical = RfLineCalculator.calculate(net.name, spec);
    warnings.addAll(electrical.warnings());
    if (electrical.currentAmpere() != null) {
      minimumWidth =
          checkCurrent(
              board,
              net,
              spec,
              electrical.currentAmpere(),
              temperatureRiseC,
              fallbackProfile,
              widths,
              limits,
              calculated,
              warnings);
      if (minimumWidth != null) {
        for (int layer = 0; layer < board.getLayerCount(); layer++) {
          if (!coplanarLayers.contains(net.netNumber + ":" + layer)) {
            continue;
          }
          if (minimumWidth > widths[layer] + 1.0e-6) {
            StackupProfile profile = profileForLayer(board, layer, fallbackProfile);
            ImpedanceSolver.SolvedGeometry microstrip =
                profile == null
                    ? null
                    : ImpedanceSolver.solveSingleEnded(
                        spec.impedanceOhm(), profile, minimumTraceWidthUm(board));
            warnings.add(
                "RF net '"
                    + net.name
                    + "' layer "
                    + board.layerStructure.layers[layer].name
                    + ": the coplanar width is too narrow for the current. "
                    + clearanceSuggestion(
                        spec.impedanceOhm(),
                        profile,
                        minimumTraceWidthUm(board),
                        microstrip == null ? widths[layer] : microstrip.traceWidthUm()));
          }
        }
      }
    }

    if (automaticNeckdown) {
      warnings.add(
          "RF net '"
              + net.name
              + "': automatic neckdown is enabled and can narrow the trace near pads.");
    }

    String currentSource =
        electrical.currentCalculated()
            ? "calculated"
            : sourceOf(net.getLabelRfSpec(), spec.currentAmpere(), Quantity.CURRENT);
    String voltageSource =
        electrical.voltageCalculated()
            ? "calculated"
            : sourceOf(net.getLabelRfSpec(), spec.peakVoltageVolt(), Quantity.VOLTAGE);
    return new RfNetResult(
        net.name,
        className,
        spec,
        sourceOf(net.getLabelRfSpec(), spec.frequencyHz(), Quantity.FREQUENCY),
        sourceOf(net.getLabelRfSpec(), spec.impedanceOhm(), Quantity.IMPEDANCE),
        currentSource,
        sourceOf(net.getLabelRfSpec(), spec.powerWatt(), Quantity.POWER),
        sourceOf(net.getLabelRfSpec(), spec.swr(), Quantity.SWR),
        voltageSource,
        electrical.currentAmpere(),
        electrical.peakVoltageVolt(),
        widths,
        achieved,
        limits,
        minimumWidth,
        new Double[0],
        new Double[0],
        coplanar,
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
      List<String> warnings,
      String groundBesideTrace,
      boolean applyVoltageClearance,
      Set<String> coplanarLayers,
      boolean[] coplanar) {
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
      StackupProfile profile = profileForLayer(board, layer, fallbackProfile);
      RfGroundBesideTrace.Decision beside =
          RfGroundBesideTrace.decide(
              board, net, layer, spec.impedanceOhm(), minWidthUm, profile, groundBesideTrace);
      if (beside.used()) {
        supported[layer] = true;
        solvedWidth[layer] = beside.widthUm();
        achieved[layer] = beside.impedanceOhm();
        supportedCount++;
        coplanarLayers.add(net.netNumber + ":" + layer);
        coplanar[layer] = true;
        logCoplanar(board, net, boardLayer, beside, applyVoltageClearance);
        continue;
      }
      if (beside.detail() != null
          && (beside.detail().contains("cannot be reached")
              || beside.detail().contains("minimum trace width"))) {
        warnings.add(
            "RF net '"
                + net.name
                + "' layer "
                + boardLayer.name
                + ": "
                + beside.detail()
                + ". "
                + clearanceSuggestion(spec.impedanceOhm(), profile, minWidthUm, solve.widthUm()));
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
        logInfo(
            board,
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
        logInfo(
            board,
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
      double currentAmpere,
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
              widthUm, copperUm, spec.frequencyHz(), temperatureRiseC, currentAmpere);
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
            && equal(classSpec.currentAmpere(), spec.currentAmpere())
            && equal(classSpec.powerWatt(), spec.powerWatt())
            && equal(classSpec.swr(), spec.swr())
            && equal(classSpec.peakVoltageVolt(), spec.peakVoltageVolt());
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

  private static Map<Integer, Double> peakVoltages(RoutingBoard board) {
    Map<Integer, Double> peaks = new LinkedHashMap<>();
    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net == null) {
        continue;
      }
      RfNetSpec spec = net.getEffectiveRfSpec();
      if (spec == null || !spec.hasAnyValue()) {
        continue;
      }
      RfLineCalculator.Result electrical = RfLineCalculator.calculate(net.name, spec);
      if (electrical.peakVoltageVolt() != null) {
        peaks.put(net.netNumber, electrical.peakVoltageVolt());
      }
    }
    return peaks;
  }

  private static StackupProfile profileForLayer(
      RoutingBoard board, int layer, StackupProfile fallbackProfile) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    if (physical != null && physical.isPresent()) {
      String layerName = board.layerStructure.layers[layer].name;
      BoardPhysicalStackup.LayerProfile layerProfile = physical.profileForLayer(layerName);
      if (layerProfile.kind() == BoardPhysicalStackup.LineKind.MICROSTRIP
          && layerProfile.profile() != null) {
        return layerProfile.profile();
      }
      return null;
    }
    if (RfVoltageClearance.isOuterSignalLayer(board, layer)) {
      return fallbackProfile;
    }
    return null;
  }

  private static void logCoplanar(
      RoutingBoard board,
      Net net,
      Layer boardLayer,
      RfGroundBesideTrace.Decision beside,
      boolean applyVoltageClearance) {
    logInfo(
        board,
        "RF net '"
            + net.name
            + "' layer "
            + boardLayer.name
            + ": coplanar width "
            + format(beside.widthUm())
            + " um for gap "
            + format(beside.gapUm() / 1000.0)
            + " mm, impedance "
            + format(beside.impedanceOhm())
            + " ohm. A microstrip width would have been "
            + format(beside.microstripWidthUm())
            + " um. The formula assumes ground on both sides along the whole trace. The ground"
            + " copper needs vias to the plane beside the trace, and Freerouting does not place"
            + " them yet. "
            + beside.detail());
    if (applyVoltageClearance) {
      logInfo(
          board,
          "RF net '"
              + net.name
              + "' layer "
              + boardLayer.name
              + ": the width depends on the printed KiCad rule, because KiCad leaves that gap"
              + " only after the rule is added and the zones are refilled.");
    }
  }

  private static String clearanceSuggestion(
      double targetOhm, StackupProfile profile, double minWidthUm, double microstripWidthUm) {
    var suggested =
        RfGroundBesideTrace.suggestedClearanceUm(targetOhm, profile, minWidthUm, microstripWidthUm);
    if (suggested.isEmpty()) {
      return "A zone clearance of about twice the dielectric height or more brings the width"
          + " close to the microstrip width.";
    }
    return "A zone clearance of about "
        + format(suggested.getAsDouble() / 1000.0)
        + " mm brings the width within 2 percent of the microstrip width.";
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

  private enum Quantity {
    FREQUENCY,
    IMPEDANCE,
    CURRENT,
    POWER,
    SWR,
    VOLTAGE
  }

  private static String sourceOf(RfNetSpec label, Double effective, Quantity quantity) {
    if (effective == null) {
      return "none";
    }
    if (label != null && labelValue(label, quantity) != null) {
      return "label";
    }
    return "class";
  }

  private static Double labelValue(RfNetSpec label, Quantity quantity) {
    return switch (quantity) {
      case FREQUENCY -> label.frequencyHz();
      case IMPEDANCE -> label.impedanceOhm();
      case CURRENT -> label.currentAmpere();
      case POWER -> label.powerWatt();
      case SWR -> label.swr();
      case VOLTAGE -> label.peakVoltageVolt();
    };
  }

  private static boolean equal(Double left, Double right) {
    if (left == null || right == null) {
      return left == null && right == null;
    }
    return Math.abs(left - right) <= 1.0e-9;
  }

  /**
   * Restores RF setup results when a board snapshot dropped them. Snapshots use Java serialization,
   * and the result list is not part of that serialized state.
   */
  public static void restoreResultsIfMissing(RoutingBoard board, List<RfNetResult> saved) {
    if (board == null || board.rules == null || saved == null || saved.isEmpty()) {
      return;
    }
    if (board.rules.getRfNetResults().isEmpty()) {
      board.rules.setRfNetResults(saved);
    }
  }

  private static void logInfo(RoutingBoard board, String message) {
    if (board.rules.isRfSetupLogging()) {
      FRLogger.info(message);
    }
  }

  private static void logWarn(RoutingBoard board, String message) {
    if (board.rules.isRfSetupLogging()) {
      FRLogger.warn(message);
    }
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
