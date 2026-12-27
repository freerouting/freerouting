package app.freerouting.core;

import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DefaultItemClearanceClasses;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaKind;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.AutorouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies board-level {@link app.freerouting.settings.RouterSettings} overrides onto a loaded
 * {@link RoutingBoard}.
 *
 * <p>Shared by both {@link app.freerouting.core.facade.HeadlessRoutingSession} and {@link
 * app.freerouting.management.HeadlessBoardManager} so CLI, in-memory headless requests, REST API,
 * and GUI board loads apply identical clearances, plane behavior, via-in-pad detection, and meander
 * constraints without duplicating logic.
 */
public final class BoardSettingsApplier {

  private static final String BOARD_EDGE_CLEARANCE_CLASS_NAME = "board_edge";
  private static final String HOLE_EDGE_CLEARANCE_CLASS_NAME = "hole_edge";
  private static final String HOLE_CLASS_SUFFIX = "+" + HOLE_EDGE_CLEARANCE_CLASS_NAME;

  private boolean edgeClearanceAppliedByOverride;
  private final Map<Integer, Integer> derivedHoleClearanceSources = new LinkedHashMap<>();

  /** Resets per-board override state (call whenever a new board is loaded into a manager). */
  public void reset() {
    edgeClearanceAppliedByOverride = false;
    derivedHoleClearanceSources.clear();
  }

  /** Applies all board-level router settings overrides onto {@code board}. */
  public void applyAll(RoutingBoard board, RoutingJob routingJob) {
    if (board == null || routingJob == null || routingJob.routerSettings == null) {
      return;
    }
    applyCopperToEdgeClearanceOverride(board, routingJob);
    applyHoleClearanceOverride(board, routingJob);
    applyHoleToHole(board, routingJob);
    applyExactCopperOverride(board, routingJob);
    applyViaInPadAutoDetection(board, routingJob);
    applyPlaneNetsOverride(board, routingJob);
    applyPlaneAsObstacleOverride(board, routingJob);
    applyClearanceToleranceOverride(board, routingJob);
    applyMeanderSettingsOverride(board, routingJob);
    board.rules.setStackedMicroviasAllowed(routingJob.routerSettings.getStackedMicroviasAllowed());
    applyBlindViaSynthesis(board, routingJob);
    applyBuriedViaSynthesis(board, routingJob);
    applyMicroviaSynthesis(board, routingJob);
  }

  /** Applies {@code router.hole_to_hole_um} to board rules. */
  public void applyHoleToHole(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.holeToHoleUm == null) {
      return;
    }
    double um = routingJob.routerSettings.holeToHoleUm;
    if (um < 0 || !Double.isFinite(um)) {
      FRLogger.warn("Ignoring router.hole_to_hole_um because it is negative: " + um);
      return;
    }
    board.rules.setMinHoleToHole(
        (int) Math.floor(board.communication.physicalToBoard(um, Unit.UM) + 0.5));
  }

  /** Applies {@code router.exact_copper} to board rules. */
  public void applyExactCopperOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.exactCopper == null) {
      return;
    }
    board.rules.setExactCopper(routingJob.routerSettings.exactCopper);
  }

  /** Auto-detects via-in-pad / via-touching-pad from existing board vias and applies to rules. */
  public void applyViaInPadAutoDetection(RoutingBoard board, RoutingJob routingJob) {
    if (board == null || routingJob == null || routingJob.routerSettings == null) {
      return;
    }
    if (routingJob.routerSettings.autorouter == null) {
      routingJob.routerSettings.autorouter = new AutorouterSettings();
    }
    Boolean viaInPad = routingJob.routerSettings.autorouter.viaInPad;
    Boolean viaTouchingPad = routingJob.routerSettings.autorouter.viaTouchingPad;
    if (viaInPad == null || viaTouchingPad == null) {
      boolean inPadDetected = false;
      boolean touchingDetected = false;
      for (Via via : board.getVias()) {
        if (!inPadDetected
            && ForcedViaInserter.holeInSmdPad(
                board, via.getPadstack(), via.getCenter(), via.netNumbers)) {
          inPadDetected = true;
          touchingDetected = true;
          break;
        }
        if (!touchingDetected
            && ForcedViaInserter.crowdsOwnPad(
                board,
                via.getPadstack(),
                via.clearanceClassIndex(),
                via.getCenter(),
                via.netNumbers != null && via.netNumbers.length > 0 ? via.netNumbers[0] : 0)) {
          touchingDetected = true;
        }
      }
      if (viaInPad == null) {
        if (inPadDetected && !Boolean.FALSE.equals(viaTouchingPad)) {
          routingJob.routerSettings.autorouter.viaInPad = true;
          if (viaTouchingPad == null) {
            routingJob.routerSettings.autorouter.viaTouchingPad = true;
          }
          FRLogger.info("The board's own vias decide: router.autorouter.via_in_pad = true.");
        } else if (touchingDetected && viaTouchingPad == null) {
          routingJob.routerSettings.autorouter.viaInPad = false;
          routingJob.routerSettings.autorouter.viaTouchingPad = true;
          FRLogger.info("The board's own vias decide: router.autorouter.via_touching_pad = true.");
        } else {
          routingJob.routerSettings.autorouter.viaInPad = false;
        }
      }
      if (routingJob.routerSettings.autorouter.viaTouchingPad == null) {
        routingJob.routerSettings.autorouter.viaTouchingPad = touchingDetected;
      }
    }
    board.rules.setViaInPad(
        Boolean.TRUE.equals(routingJob.routerSettings.autorouter.viaInPad),
        Boolean.TRUE.equals(routingJob.routerSettings.autorouter.viaTouchingPad));
  }

  /** Applies {@code router.hole_clearance_um} to board rules and NPTH keepout classes. */
  public void applyHoleClearanceOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.holeClearanceUm == null) {
      return;
    }

    double configuredClearanceUm = routingJob.routerSettings.holeClearanceUm;
    if (configuredClearanceUm < 0) {
      FRLogger.warn(
          "Ignoring router.hole_clearance_um because it is negative: " + configuredClearanceUm);
      return;
    }
    if (board.rules == null) {
      FRLogger.warn("Ignoring router.hole_clearance_um because board rules are unavailable.");
      return;
    }

    int configuredClearanceBoardUnits =
        (int) Math.round(board.communication.physicalToBoard(configuredClearanceUm, Unit.UM));
    boolean changed = configuredClearanceBoardUnits != board.rules.getHoleClearance();
    board.rules.setHoleClearance(configuredClearanceBoardUnits);
    int holeKeepouts = 0;
    if (configuredClearanceBoardUnits > 0) {
      holeKeepouts = assignHoleKeepoutClearanceClass(board, configuredClearanceBoardUnits);
    }
    if (changed || holeKeepouts > 0) {
      board.searchTreeManager.reinsertTreeItems();
    }

    if (configuredClearanceBoardUnits > 0) {
      FRLogger.info(
          "Applied drill-hole clearance override: "
              + configuredClearanceUm
              + " um ("
              + configuredClearanceBoardUnits
              + " board units)"
              + (holeKeepouts > 0 ? ", " + holeKeepouts + " hole keepouts reclassified." : "."));
    }
  }

  private int assignHoleKeepoutClearanceClass(RoutingBoard board, int holeClearanceBoardUnits) {
    var matrix = board.rules.clearanceMatrix;
    if (matrix == null) {
      return 0;
    }
    List<ObstacleArea> holeKeepouts = new ArrayList<>();
    for (Item item : board.getItems()) {
      if (item.getClass() != ObstacleArea.class) {
        continue;
      }
      ObstacleArea keepout = (ObstacleArea) item;
      if (keepout.getComponentId() > 0 && keepout.getArea() instanceof Circle) {
        holeKeepouts.add(keepout);
      }
    }
    if (holeKeepouts.isEmpty()) {
      return 0;
    }
    int holeEdgeClassNo = matrix.getNo(HOLE_EDGE_CLEARANCE_CLASS_NAME);
    if (holeEdgeClassNo < 0) {
      matrix.appendClass(HOLE_EDGE_CLEARANCE_CLASS_NAME);
      holeEdgeClassNo = matrix.getNo(HOLE_EDGE_CLEARANCE_CLASS_NAME);
    }
    if (holeEdgeClassNo < 0) {
      FRLogger.warn(
          "Unable to create/find the hole_edge clearance class for the hole clearance override.");
      return 0;
    }
    int defaultAreaClassNo =
        board
            .rules
            .getDefaultNetClass()
            .defaultItemClearanceClasses
            .get(DefaultItemClearanceClasses.ItemClass.AREA);
    Map<Integer, Integer> sourceOfHoleClass = new LinkedHashMap<>();
    sourceOfHoleClass.put(holeEdgeClassNo, defaultAreaClassNo);
    Map<ObstacleArea, Integer> targetOfKeepout = new LinkedHashMap<>();
    for (ObstacleArea keepout : holeKeepouts) {
      int current = keepout.clearanceClassIndex();
      int target;
      if (current == holeEdgeClassNo || current <= 0 || current == defaultAreaClassNo) {
        target = holeEdgeClassNo;
      } else if (derivedHoleClearanceSources.containsKey(current)) {
        target = current;
        sourceOfHoleClass.putIfAbsent(current, derivedHoleClearanceSources.get(current));
      } else {
        Integer existingDerived = findDerivedHoleClassForSource(current);
        if (existingDerived != null) {
          target = existingDerived;
          sourceOfHoleClass.putIfAbsent(target, current);
        } else {
          String currentName = matrix.getName(current);
          if (currentName == null) {
            target = holeEdgeClassNo;
          } else {
            String baseName = currentName + HOLE_CLASS_SUFFIX;
            String name = baseName;
            int disambiguator = 2;
            while (matrix.getNo(name) >= 0) {
              name = baseName + "_" + disambiguator++;
            }
            matrix.appendClass(name);
            target = matrix.getNo(name);
            if (target < 0) {
              FRLogger.warn(
                  "Unable to create the " + name + " clearance class: keepout left as is.");
              continue;
            }
            derivedHoleClearanceSources.put(target, current);
            sourceOfHoleClass.putIfAbsent(target, current);
          }
        }
      }
      targetOfKeepout.put(keepout, target);
    }
    for (Map.Entry<Integer, Integer> holeClass : sourceOfHoleClass.entrySet()) {
      int classNo = holeClass.getKey();
      int source = holeClass.getValue();
      for (int layer = 0; layer < matrix.getLayerCount(); layer++) {
        for (int other = 1; other < matrix.getClassCount(); other++) {
          int otherSource = sourceOfHoleClass.getOrDefault(other, other);
          int value =
              Math.max(holeClearanceBoardUnits, matrix.getValue(source, otherSource, layer, false));
          matrix.setValue(classNo, other, layer, value);
          matrix.setValue(other, classNo, layer, value);
        }
      }
    }
    int reclassified = 0;
    for (Map.Entry<ObstacleArea, Integer> entry : targetOfKeepout.entrySet()) {
      ObstacleArea keepout = entry.getKey();
      if (keepout.clearanceClassIndex() != entry.getValue()) {
        keepout.setClearanceClassIndex(entry.getValue());
        keepout.clearDerivedData();
        reclassified++;
      }
    }
    return reclassified;
  }

  private Integer findDerivedHoleClassForSource(int sourceClassNo) {
    for (Map.Entry<Integer, Integer> entry : derivedHoleClearanceSources.entrySet()) {
      if (entry.getValue() == sourceClassNo) {
        return entry.getKey();
      }
    }
    return null;
  }

  /** Applies {@code router.copper_to_edge_clearance_um} to the board outline clearance class. */
  public void applyCopperToEdgeClearanceOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.copperToEdgeClearanceUm == null) {
      return;
    }

    double configuredClearanceUm = routingJob.routerSettings.copperToEdgeClearanceUm;
    if (configuredClearanceUm < 0) {
      FRLogger.warn(
          "Ignoring router.copper_to_edge_clearance_um because it is negative: "
              + configuredClearanceUm);
      return;
    }
    if (board.rules == null || board.rules.clearanceMatrix == null) {
      FRLogger.warn(
          "Ignoring router.copper_to_edge_clearance_um because board rules are unavailable.");
      return;
    }

    var outline = board.getOutline();
    if (outline == null) {
      FRLogger.warn(
          "Ignoring router.copper_to_edge_clearance_um because the board outline is unavailable.");
      return;
    }

    int defaultAreaClassNo =
        board
            .rules
            .getDefaultNetClass()
            .defaultItemClearanceClasses
            .get(DefaultItemClearanceClasses.ItemClass.AREA);
    boolean usesFallbackOutlineClass = outline.clearanceClassIndex() == defaultAreaClassNo;
    boolean usesDefaultEdgeClearanceValue =
        Math.abs(configuredClearanceUm - DefaultSettings.DEFAULT_COPPER_TO_EDGE_CLEARANCE_UM)
            < 1e-9;
    if (usesDefaultEdgeClearanceValue
        && !usesFallbackOutlineClass
        && !edgeClearanceAppliedByOverride) {
      return;
    }

    int configuredClearanceBoardUnits =
        (int) Math.round(board.communication.physicalToBoard(configuredClearanceUm, Unit.UM));

    if (usesDefaultEdgeClearanceValue) {
      double maximumPinClearance = outline.maximumPinClearance();
      if (maximumPinClearance < configuredClearanceBoardUnits) {
        int cappedClearanceBoardUnits = (int) Math.max(0, Math.floor(maximumPinClearance));
        FRLogger.debug(
            "Copper-to-edge clearance capped from "
                + configuredClearanceBoardUnits
                + " to "
                + cappedClearanceBoardUnits
                + " board units because a pin is closer to the board outline.");
        configuredClearanceBoardUnits = cappedClearanceBoardUnits;
      }
    }

    var matrix = board.rules.clearanceMatrix;
    int boardEdgeClassNo = matrix.getNo(BOARD_EDGE_CLEARANCE_CLASS_NAME);
    if (boardEdgeClassNo < 0) {
      matrix.appendClass(BOARD_EDGE_CLEARANCE_CLASS_NAME);
      boardEdgeClassNo = matrix.getNo(BOARD_EDGE_CLEARANCE_CLASS_NAME);
    }
    if (boardEdgeClassNo < 0) {
      FRLogger.warn(
          "Unable to create/find the board_edge clearance class for copper-to-edge override.");
      return;
    }

    for (int layer = 0; layer < matrix.getLayerCount(); layer++) {
      for (int classNo = 1; classNo < matrix.getClassCount(); classNo++) {
        matrix.setValue(boardEdgeClassNo, classNo, layer, configuredClearanceBoardUnits);
        matrix.setValue(classNo, boardEdgeClassNo, layer, configuredClearanceBoardUnits);
      }
    }

    if (board.searchTreeManager != null) {
      board.searchTreeManager.remove(outline);
    }
    outline.setClearanceClassIndex(boardEdgeClassNo);
    edgeClearanceAppliedByOverride = true;
    outline.clearDerivedData();
    if (board.searchTreeManager != null) {
      board.searchTreeManager.insert(outline);
    }
    outline.updateSlicesToTraceWidths();

    FRLogger.debug(
        "Applied copper-to-edge clearance override: "
            + configuredClearanceUm
            + " um ("
            + configuredClearanceBoardUnits
            + " board units).");
  }

  /** Applies {@code router.plane_nets} to matching nets on the board. */
  public void applyPlaneNetsOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || board.rules.nets == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.planeNets == null) {
      return;
    }

    for (String netName : routingJob.routerSettings.planeNets) {
      if (netName == null || netName.isBlank()) {
        continue;
      }
      Collection<Net> matchingNets = board.rules.nets.get(netName.trim());
      for (Net net : matchingNets) {
        if (!net.containsPlane()) {
          net.setContainsPlane(true);
          FRLogger.info(
              "Configured net '" + net.name + "' as a power plane net via router.plane_nets.");
        }
      }
    }
  }

  /** Applies {@code router.plane_as_obstacle} to the board. */
  public void applyPlaneAsObstacleOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.planeAsObstacle == null) {
      return;
    }

    boolean asObstacle = routingJob.routerSettings.planeAsObstacle;
    board.changePlaneAsObstacle(asObstacle);
    FRLogger.debug("Applied plane_as_obstacle override: " + asObstacle);
  }

  /** Applies {@code router.clearance_tolerance_um} to board rules and DRC settings. */
  public void applyClearanceToleranceOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || routingJob == null
        || routingJob.routerSettings == null
        || routingJob.routerSettings.clearanceToleranceUm == null) {
      return;
    }

    double toleranceUm = routingJob.routerSettings.clearanceToleranceUm;
    if (!Double.isFinite(toleranceUm) || toleranceUm < 0) {
      FRLogger.warn(
          "Ignoring router.clearance_tolerance_um because it is invalid (must be finite and >= 0): "
              + toleranceUm);
      return;
    }

    board.rules.clearanceToleranceUm = toleranceUm;
    if (routingJob.drcSettings != null) {
      routingJob.drcSettings.clearanceToleranceUm = toleranceUm;
    }
    FRLogger.debug("Applied clearance tolerance: " + toleranceUm + " um.");
  }

  /** Applies meander pattern settings overrides to default board meander constraints. */
  public void applyMeanderSettingsOverride(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || board.communication == null
        || routingJob == null
        || routingJob.routerSettings == null) {
      return;
    }

    int boardResolution = Math.max(1, board.communication.resolution);
    double mmToBoardScale = Unit.scale(boardResolution, Unit.MM, board.communication.unit);
    board.rules.initDefaultMeanderConstraints(mmToBoardScale);

    var settings = routingJob.routerSettings;
    if (settings.meanderMinAmplitudeMm == null
        && settings.meanderMaxAmplitudeMm == null
        && settings.meanderSpacingMm == null
        && settings.meanderCornerStyle == null
        && settings.meanderRadiusPercentage == null
        && settings.meanderSingleSided == null) {
      return;
    }

    boolean usesDefaultValues =
        (settings.meanderMinAmplitudeMm == null
                || Math.abs(
                        settings.meanderMinAmplitudeMm
                            - DefaultSettings.DEFAULT_MEANDER_MIN_AMPLITUDE_MM)
                    < 1e-9)
            && (settings.meanderMaxAmplitudeMm == null
                || Math.abs(
                        settings.meanderMaxAmplitudeMm
                            - DefaultSettings.DEFAULT_MEANDER_MAX_AMPLITUDE_MM)
                    < 1e-9)
            && (settings.meanderSpacingMm == null
                || Math.abs(settings.meanderSpacingMm - DefaultSettings.DEFAULT_MEANDER_SPACING_MM)
                    < 1e-9)
            && (settings.meanderCornerStyle == null
                || DefaultSettings.DEFAULT_MEANDER_CORNER_STYLE.equalsIgnoreCase(
                    settings.meanderCornerStyle))
            && (settings.meanderRadiusPercentage == null
                || Math.abs(
                        settings.meanderRadiusPercentage
                            - DefaultSettings.DEFAULT_MEANDER_RADIUS_PERCENTAGE)
                    < 1e-9)
            && (settings.meanderSingleSided == null
                || settings.meanderSingleSided == DefaultSettings.DEFAULT_MEANDER_SINGLE_SIDED);

    if (usesDefaultValues) {
      return;
    }

    double minAmpMm =
        settings.meanderMinAmplitudeMm != null
            ? settings.meanderMinAmplitudeMm
            : DefaultSettings.DEFAULT_MEANDER_MIN_AMPLITUDE_MM;
    double maxAmpMm =
        settings.meanderMaxAmplitudeMm != null
            ? settings.meanderMaxAmplitudeMm
            : DefaultSettings.DEFAULT_MEANDER_MAX_AMPLITUDE_MM;
    double spacingMm =
        settings.meanderSpacingMm != null
            ? settings.meanderSpacingMm
            : DefaultSettings.DEFAULT_MEANDER_SPACING_MM;
    CornerStyle cornerStyle =
        settings.meanderCornerStyle != null
            ? CornerStyle.parse(settings.meanderCornerStyle)
            : CornerStyle.valueOf(DefaultSettings.DEFAULT_MEANDER_CORNER_STYLE);
    double radiusPct =
        settings.meanderRadiusPercentage != null
            ? settings.meanderRadiusPercentage
            : DefaultSettings.DEFAULT_MEANDER_RADIUS_PERCENTAGE;
    boolean singleSided =
        settings.meanderSingleSided != null
            ? settings.meanderSingleSided
            : DefaultSettings.DEFAULT_MEANDER_SINGLE_SIDED;

    for (MeanderPatternType type : MeanderPatternType.values()) {
      double defaultTypeSpacingMm =
          switch (type) {
            case DIFF_PAIR -> NetMeanderConstraint.DEFAULT_SPACING_DIFF_PAIR_MM;
            case DIFF_PAIR_SKEW -> NetMeanderConstraint.DEFAULT_SPACING_DIFF_PAIR_SKEW_MM;
            case SINGLE_TRACK -> NetMeanderConstraint.DEFAULT_SPACING_SINGLE_TRACK_MM;
          };
      double typeSpacingMm =
          (settings.meanderSpacingMm != null) ? settings.meanderSpacingMm : defaultTypeSpacingMm;

      NetMeanderConstraint constraint =
          NetMeanderConstraint.ofMm(
              minAmpMm,
              maxAmpMm,
              typeSpacingMm,
              cornerStyle,
              radiusPct,
              singleSided,
              mmToBoardScale);

      board.rules.setDefaultMeanderConstraint(type, constraint);
      FRLogger.debug(
          "Applied meander pattern settings to board rules default constraint for "
              + type
              + ": "
              + constraint);
    }
  }

  /**
   * Synthesizes default outer-to-inner blind via padstacks and {@link ViaInfo} rules on 3+ layer
   * boards when both {@code blind_vias_allowed} and {@code auto_generate_blind_vias} are enabled
   * and a {@link ViaRule} does not already define any blind via.
   */
  public static void applyBlindViaSynthesis(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || board.library == null
        || board.library.padstacks == null
        || routingJob == null
        || routingJob.routerSettings == null) {
      return;
    }
    if (!routingJob.routerSettings.getBlindViasAllowed()
        || !routingJob.routerSettings.getAutoGenerateBlindVias()) {
      return;
    }
    int layerCount = board.getLayerCount();
    if (layerCount < 3) {
      return;
    }

    int firstInnerSignal = -1;
    int lastInnerSignal = -1;
    for (int l = 1; l < layerCount - 1; l++) {
      if (board.layerStructure.layers[l].isSignal) {
        if (firstInnerSignal < 0) {
          firstInnerSignal = l;
        }
        lastInnerSignal = l;
      }
    }

    for (ViaRule rule : board.rules.viaRules) {
      if (rule == null || hasViaKind(rule, ViaKind.BLIND)) {
        continue;
      }
      ViaInfo template = findTemplateVia(rule, board);
      if (template == null) {
        continue;
      }
      Padstack templatePadstack = template.getPadstack();
      ConvexShape templateShape = templatePadstack.getShape(templatePadstack.fromLayer());
      if (templateShape == null) {
        continue;
      }
      synthesizeViaSpan(board, rule, template, templateShape, null, false, "blind", 0, 1);
      synthesizeViaSpan(
          board,
          rule,
          template,
          templateShape,
          null,
          false,
          "blind",
          layerCount - 2,
          layerCount - 1);
      if (firstInnerSignal > 1) {
        synthesizeViaSpan(
            board, rule, template, templateShape, null, false, "blind", 0, firstInnerSignal);
      }
      if (lastInnerSignal >= 1 && lastInnerSignal < layerCount - 2) {
        synthesizeViaSpan(
            board,
            rule,
            template,
            templateShape,
            null,
            false,
            "blind",
            lastInnerSignal,
            layerCount - 1);
      }
    }
  }

  /**
   * Synthesizes default adjacent-layer HDI microvia padstacks and {@link ViaInfo} rules on 3+ layer
   * boards when both {@code microvias_allowed} and {@code auto_generate_microvias} are enabled and
   * a {@link ViaRule} does not already define any microvia.
   */
  public static void applyMicroviaSynthesis(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || board.library == null
        || board.library.padstacks == null
        || board.communication == null
        || routingJob == null
        || routingJob.routerSettings == null) {
      return;
    }
    if (!routingJob.routerSettings.getMicroviasAllowed()
        || !routingJob.routerSettings.getAutoGenerateMicrovias()) {
      return;
    }
    int layerCount = board.getLayerCount();
    if (layerCount < 3) {
      return;
    }

    double padDiameterUm = routingJob.routerSettings.getMicroviaDiameterUm();
    double drillDiameterUm = routingJob.routerSettings.getMicroviaDrillUm();
    if (!Double.isFinite(padDiameterUm)
        || !Double.isFinite(drillDiameterUm)
        || padDiameterUm <= 0.0
        || drillDiameterUm <= 0.0
        || drillDiameterUm >= padDiameterUm) {
      FRLogger.warn(
          "Skipping microvia synthesis due to invalid dimensions: microvia_diameter_um="
              + padDiameterUm
              + ", microvia_drill_um="
              + drillDiameterUm
              + " (both must be > 0 and drill < diameter).");
      return;
    }
    int padRadius =
        Math.max(
            1,
            (int)
                Math.round(
                    board.communication.physicalToBoard(
                        padDiameterUm * 0.5, app.freerouting.board.model.structure.Unit.UM)));
    double drillRadius =
        Math.max(
            0.0,
            board.communication.physicalToBoard(
                drillDiameterUm * 0.5, app.freerouting.board.model.structure.Unit.UM));
    ConvexShape microviaShape =
        new app.freerouting.geometry.planar.Circle(
            new app.freerouting.geometry.planar.IntPoint(0, 0), padRadius);
    boolean stackedAllowed = routingJob.routerSettings.getStackedMicroviasAllowed();

    for (ViaRule rule : board.rules.viaRules) {
      if (rule == null || hasViaKind(rule, ViaKind.MICROVIA)) {
        continue;
      }
      ViaInfo template = findTemplateVia(rule, board);
      if (template == null) {
        continue;
      }
      synthesizeViaSpan(board, rule, template, microviaShape, drillRadius, true, "microvia", 0, 1);
      synthesizeViaSpan(
          board,
          rule,
          template,
          microviaShape,
          drillRadius,
          true,
          "microvia",
          layerCount - 2,
          layerCount - 1);
      if (stackedAllowed && layerCount >= 6) {
        if (board.layerStructure.layers[1].isSignal && board.layerStructure.layers[2].isSignal) {
          synthesizeViaSpan(
              board, rule, template, microviaShape, drillRadius, true, "microvia", 1, 2);
        }
        if (board.layerStructure.layers[layerCount - 3].isSignal
            && board.layerStructure.layers[layerCount - 2].isSignal) {
          synthesizeViaSpan(
              board,
              rule,
              template,
              microviaShape,
              drillRadius,
              true,
              "microvia",
              layerCount - 3,
              layerCount - 2);
        }
      }
    }
  }

  /**
   * Synthesizes default inner-signal-layer buried via padstacks and {@link ViaInfo} rules on 4+
   * layer boards when both {@code buried_vias_allowed} and {@code auto_generate_buried_vias} are
   * enabled and a {@link ViaRule} does not already define any buried via.
   */
  public static void applyBuriedViaSynthesis(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || board.library == null
        || board.library.padstacks == null
        || routingJob == null
        || routingJob.routerSettings == null) {
      return;
    }
    if (!routingJob.routerSettings.getBuriedViasAllowed()
        || !routingJob.routerSettings.getAutoGenerateBuriedVias()) {
      return;
    }
    int layerCount = board.getLayerCount();
    if (layerCount < 4) {
      return;
    }
    List<Integer> innerSignalLayers = new ArrayList<>();
    for (int l = 1; l < layerCount - 1; l++) {
      if (board.layerStructure.layers[l].isSignal) {
        innerSignalLayers.add(l);
      }
    }
    if (innerSignalLayers.size() < 2) {
      return;
    }

    for (ViaRule rule : board.rules.viaRules) {
      if (rule == null || hasViaKind(rule, ViaKind.BURIED)) {
        continue;
      }
      ViaInfo template = findTemplateVia(rule, board);
      if (template == null) {
        continue;
      }
      Padstack templatePadstack = template.getPadstack();
      ConvexShape templateShape = templatePadstack.getShape(templatePadstack.fromLayer());
      if (templateShape == null) {
        continue;
      }
      for (int i = 0; i < innerSignalLayers.size() - 1; i++) {
        synthesizeViaSpan(
            board,
            rule,
            template,
            templateShape,
            null,
            false,
            "buried",
            innerSignalLayers.get(i),
            innerSignalLayers.get(i + 1));
      }
      if (innerSignalLayers.size() > 2) {
        synthesizeViaSpan(
            board,
            rule,
            template,
            templateShape,
            null,
            false,
            "buried",
            innerSignalLayers.get(0),
            innerSignalLayers.get(innerSignalLayers.size() - 1));
      }
    }
  }

  private static boolean hasViaKind(ViaRule rule, ViaKind kind) {
    for (int i = 0; i < rule.viaCount(); i++) {
      ViaInfo via = rule.getVia(i);
      if (via != null && via.getPadstack() != null && ViaKind.classify(via.getPadstack()) == kind) {
        return true;
      }
    }
    return false;
  }

  private static ViaInfo findTemplateVia(ViaRule rule, RoutingBoard board) {
    for (int i = 0; i < rule.viaCount(); i++) {
      ViaInfo via = rule.getVia(i);
      if (via != null
          && via.getPadstack() != null
          && via.getPadstack().getShape(via.getPadstack().fromLayer()) != null) {
        return via;
      }
    }
    for (int i = 0; i < board.rules.viaInfos.count(); i++) {
      ViaInfo via = board.rules.viaInfos.get(i);
      if (via != null
          && via.getPadstack() != null
          && via.getPadstack().getShape(via.getPadstack().fromLayer()) != null) {
        return via;
      }
    }
    return null;
  }

  private static void synthesizeViaSpan(
      RoutingBoard board,
      ViaRule rule,
      ViaInfo template,
      ConvexShape spanShape,
      Double drillRadiusOverride,
      boolean isMicrovia,
      String prefix,
      int fromLayer,
      int toLayer) {
    Padstack templatePadstack = template.getPadstack();
    String name = prefix + "_" + templatePadstack.name + "_L" + fromLayer + "_L" + toLayer;
    Padstack synthesizedPadstack = board.library.padstacks.get(name);
    if (synthesizedPadstack == null) {
      ConvexShape[] shapes = new ConvexShape[board.getLayerCount()];
      for (int l = fromLayer; l <= toLayer; l++) {
        shapes[l] = spanShape;
      }
      synthesizedPadstack =
          board.library.padstacks.add(
              name, shapes, templatePadstack.attachAllowed, templatePadstack.placedAbsolute);
      synthesizedPadstack.explicitDrillRadius =
          drillRadiusOverride != null ? drillRadiusOverride : templatePadstack.explicitDrillRadius;
      synthesizedPadstack.setMicrovia(isMicrovia);
      board.library.addViaPadstack(synthesizedPadstack);
    }

    ViaInfo viaInfo = board.rules.viaInfos.get(name);
    if (viaInfo == null) {
      viaInfo =
          new ViaInfo(
              name,
              synthesizedPadstack,
              template.getClearanceClassIndex(),
              template.attachSmdAllowed(),
              board.rules);
      board.rules.viaInfos.add(viaInfo);
    }
    if (!rule.contains(viaInfo)) {
      rule.appendVia(viaInfo);
    }
  }
}
