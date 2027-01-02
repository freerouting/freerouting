package app.freerouting.core;

import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.io.kicad.KiCadBoardStackup;
import app.freerouting.io.kicad.KiCadBoardZones;
import app.freerouting.io.kicad.KiCadDesignRules;
import app.freerouting.io.kicad.KiCadRuleCondition;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardPhysicalStackup;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DefaultItemClearanceClasses;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.RfBoardSetup;
import app.freerouting.rules.RfKiCadFillClearance;
import app.freerouting.rules.StackupProfile;
import app.freerouting.rules.TuningRuleAdvisor;
import app.freerouting.settings.AutorouterSettings;
import app.freerouting.settings.FeatureFlagsSettings;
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
  private int rfSetupPasses;

  /** Resets per-board override state (call whenever a new board is loaded into a manager). */
  public void reset() {
    edgeClearanceAppliedByOverride = false;
    derivedHoleClearanceSources.clear();
    rfSetupPasses = 0;
  }

  /** Applies all board-level router settings overrides onto {@code board}. */
  public void applyAll(RoutingBoard board, RoutingJob routingJob) {
    applyAll(board, routingJob, true);
  }

  /**
   * Applies all board-level router settings overrides onto {@code board} except the physical
   * stackup, which the caller applies itself.
   */
  public void applyAllExceptStackup(RoutingBoard board, RoutingJob routingJob) {
    applyAll(board, routingJob, false);
  }

  private void applyAll(RoutingBoard board, RoutingJob routingJob, boolean withStackup) {
    if (board == null || routingJob == null || routingJob.routerSettings == null) {
      return;
    }
    rfSetupPasses = 0;
    applyCopperToEdgeClearanceOverride(board, routingJob);
    applyHoleClearanceOverride(board, routingJob);
    applyHoleToHole(board, routingJob);
    applyExactCopperOverride(board, routingJob);
    applyViaInPadAutoDetection(board, routingJob);
    applyPlaneNetsOverride(board, routingJob);
    applyPlaneAsObstacleOverride(board, routingJob);
    applyClearanceToleranceOverride(board, routingJob);
    applyMeanderSettingsOverride(board, routingJob);
    if (withStackup) {
      applyPhysicalStackup(board, routingJob);
    }
    applyDiffPairAdvisorSettings(board, routingJob);
    applyRfNetSettings(board, routingJob);
  }

  /**
   * Parses RF net-class names and labels, optionally sets impedance widths, and optionally raises
   * voltage clearance. Runs after the physical stackup and after KiCad design rules are on the
   * board. Call again after differential-pair detection.
   */
  public void applyRfNetSettings(RoutingBoard board, RoutingJob routingJob) {
    if (board == null || board.rules == null || routingJob == null) {
      return;
    }
    if (routingJob.routerSettings != null
        && routingJob.routerSettings.rf != null
        && !routingJob.routerSettings.rf.featuresEnabled()) {
      return;
    }
    boolean derive = false;
    double rise = 20.0;
    if (routingJob.routerSettings != null && routingJob.routerSettings.rf != null) {
      derive = Boolean.TRUE.equals(routingJob.routerSettings.rf.deriveWidthsFromStackup);
      if (routingJob.routerSettings.rf.maxTemperatureRiseC != null
          && Double.isFinite(routingJob.routerSettings.rf.maxTemperatureRiseC)
          && routingJob.routerSettings.rf.maxTemperatureRiseC > 0.0) {
        rise = routingJob.routerSettings.rf.maxTemperatureRiseC;
      }
    }
    StackupProfile fallback = null;
    if (derive && routingJob.routerSettings != null) {
      fallback = resolveStackupProfile(routingJob.routerSettings.stackupProfile, board);
    }
    copyKiCadFillClearance(board, routingJob);
    board.rules.setRfSetupLogging(rfSetupPasses == 0);
    rfSetupPasses++;
    boolean neckdown =
        routingJob.routerSettings != null && routingJob.routerSettings.getAutomaticNeckdown();
    boolean applyVoltage = false;
    String coating = "none";
    double factor = 1.0;
    String groundBeside = "ignore";
    if (routingJob.routerSettings != null && routingJob.routerSettings.rf != null) {
      applyVoltage = Boolean.TRUE.equals(routingJob.routerSettings.rf.applyVoltageClearance);
      if (routingJob.routerSettings.rf.outerLayerCoating != null
          && !routingJob.routerSettings.rf.outerLayerCoating.isBlank()) {
        coating = routingJob.routerSettings.rf.outerLayerCoating;
      }
      if (routingJob.routerSettings.rf.voltageClearanceFactor != null
          && Double.isFinite(routingJob.routerSettings.rf.voltageClearanceFactor)) {
        factor = routingJob.routerSettings.rf.voltageClearanceFactor;
      }
      if (routingJob.routerSettings.rf.groundBesideTrace != null
          && !routingJob.routerSettings.rf.groundBesideTrace.isBlank()) {
        groundBeside = routingJob.routerSettings.rf.groundBesideTrace;
      }
    }
    RfBoardSetup.apply(
        board, derive, rise, fallback, neckdown, applyVoltage, coating, factor, groundBeside);
    board.rules.setRfSetupLogging(true);
    if (routingJob.routerSettings != null
        && routingJob.routerSettings.rf != null
        && routingJob.routerSettings.rf.surrogateModel != null
        && !routingJob.routerSettings.rf.surrogateModel.isBlank()) {
      try {
        routingJob.loadSurrogateModel();
      } catch (RuntimeException e) {
        if (Boolean.TRUE.equals(routingJob.routerSettings.rf.layoutSuggestion)
            && Boolean.TRUE.equals(routingJob.routerSettings.rf.layoutRfScoring)) {
          throw new IllegalArgumentException(
              "Layout placement stopped: the v23_measured network is switched on but cannot be"
                  + " used ("
                  + e.getMessage()
                  + "). Check router.rf.surrogate_model or switch the network off.",
              e);
        }
        throw e;
      }
    }
  }

  /**
   * Copies KiCad physical stackup onto the board and fills missing copper Z positions. Must run
   * before impedance settings, which read {@link BoardRules#getPhysicalStackup()}.
   */
  public void applyPhysicalStackup(RoutingBoard board, RoutingJob routingJob) {
    if (board == null || board.rules == null || routingJob == null) {
      return;
    }
    if (routingJob.kicadBoardStackup == null || !routingJob.kicadBoardStackup.isPresent()) {
      return;
    }
    try {
      String[] boardLayerNames = boardLayerNames(board);
      int applied =
          board.layerStructure.applyLayerZPositions(
              routingJob.kicadBoardStackup.layerZPositionsForBoard(boardLayerNames));
      if (applied > 0) {
        FRLogger.info(
            "KiCad board '"
                + routingJob.kicadBoardStackup.sourceName()
                + "': applied stackup Z positions to "
                + applied
                + " layer(s).");
      }
      BoardPhysicalStackup physical =
          routingJob.kicadBoardStackup.toPhysicalStackupForBoard(boardLayerNames);
      if (physical != null) {
        board.rules.setPhysicalStackup(physical);
      }
    } catch (RuntimeException e) {
      FRLogger.warn(
          "Ignoring incomplete KiCad stackup '"
              + routingJob.kicadBoardStackup.sourceName()
              + "': "
              + e.getMessage());
    }
  }

  private static String[] boardLayerNames(RoutingBoard board) {
    String[] names = new String[board.getLayerCount()];
    for (int i = 0; i < names.length; i++) {
      names[i] = board.layerStructure.layers[i] != null ? board.layerStructure.layers[i].name : "";
    }
    return names;
  }

  /**
   * Copies KiCad zone clearance and custom rules onto the board for the RF ground-copper warning.
   * {@code rules} does not read KiCad files.
   */
  private static void copyKiCadFillClearance(RoutingBoard board, RoutingJob routingJob) {
    boolean zonesRead = routingJob.kicadBoardZones != null;
    List<RfKiCadFillClearance.Zone> zones = new ArrayList<>();
    if (zonesRead) {
      for (KiCadBoardZones.Zone zone : routingJob.kicadBoardZones.zones()) {
        zones.add(new RfKiCadFillClearance.Zone(zone.netName(), zone.layers(), zone.clearanceUm()));
      }
    }
    boolean rulesRead = routingJob.kicadDesignRules != null;
    List<RfKiCadFillClearance.Rule> rules = new ArrayList<>();
    if (rulesRead) {
      for (KiCadDesignRules.Rule rule : routingJob.kicadDesignRules.rules()) {
        if (rule.ignored() || rule.clearanceUm() == null) {
          continue;
        }
        KiCadRuleCondition condition = rule.condition();
        boolean unsupported = condition != null && !condition.unsupportedParts().isEmpty();
        RfKiCadFillClearance.PairCondition matcher =
            condition == null
                ? (firstNet, firstClass, secondNet, secondClass) -> Boolean.TRUE
                : (firstNet, firstClass, secondNet, secondClass) ->
                    evaluateClearanceCondition(
                        condition, firstNet, firstClass, secondNet, secondClass);
        rules.add(
            new RfKiCadFillClearance.Rule(
                rule.layer(), matcher, rule.clearanceUm() / 1000.0, unsupported));
      }
    }
    Map<String, String> canonical = new LinkedHashMap<>();
    KiCadBoardStackup stackup = routingJob.kicadBoardStackup;
    if (stackup != null) {
      for (KiCadBoardStackup.CopperLayerName layerName : stackup.copperLayerNames()) {
        canonical.put(layerName.boardName(), layerName.canonicalName());
      }
    }
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(zonesRead, zones, rulesRead, rules, canonical));
  }

  private static Boolean evaluateClearanceCondition(
      KiCadRuleCondition condition,
      String firstNet,
      String firstClass,
      String secondNet,
      String secondClass) {
    KiCadRuleCondition.Item first =
        new KiCadRuleCondition.Item(
            KiCadRuleCondition.ItemType.TRACK,
            firstNet,
            firstClass,
            null,
            null,
            false,
            null,
            null,
            false);
    KiCadRuleCondition.Item second =
        new KiCadRuleCondition.Item(
            KiCadRuleCondition.ItemType.ZONE,
            secondNet,
            secondClass,
            null,
            null,
            false,
            null,
            null,
            false);
    return switch (condition.evaluate(first, second)) {
      case TRUE -> Boolean.TRUE;
      case FALSE -> Boolean.FALSE;
      case UNKNOWN -> null;
    };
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
          FRLogger.info(
              "The board's own vias decide: router.autorouter.via_touching_pad =" + " true.");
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
          "Unable to create/find the hole_edge clearance class for the hole clearance"
              + " override.");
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
          "Ignoring router.copper_to_edge_clearance_um because board rules are" + " unavailable.");
      return;
    }

    var outline = board.getOutline();
    if (outline == null) {
      FRLogger.warn(
          "Ignoring router.copper_to_edge_clearance_um because the board outline is"
              + " unavailable.");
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
          "Unable to create/find the board_edge clearance class for copper-to-edge" + " override.");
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
          "Ignoring router.clearance_tolerance_um because it is invalid (must be finite"
              + " and >= 0): "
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
    if (settings.meanderSelfSpacingFactor != null
        && Double.isFinite(settings.meanderSelfSpacingFactor)
        && settings.meanderSelfSpacingFactor >= 1.0) {
      board.rules.setMeanderSelfSpacingFactor(settings.meanderSelfSpacingFactor);
    }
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
   * Runs headless differential-pair auto-detection and optional target-impedance solving when
   * requested via {@code router.auto_detect_diff_pairs} or {@code
   * router.diff_pair_target_impedance_ohms}.
   */
  public void applyDiffPairAdvisorSettings(RoutingBoard board, RoutingJob routingJob) {
    if (board == null
        || board.rules == null
        || routingJob == null
        || routingJob.routerSettings == null) {
      return;
    }
    var settings = routingJob.routerSettings;
    boolean solvingImpedance =
        FeatureFlagsSettings.isDiffPairRoutingEnabled() && settings.isAutoDetectDiffPairsEnabled();
    Double targetZdiff = settings.diffPairTargetImpedanceOhms;
    if (targetZdiff != null) {
      solvingImpedance = true;
    }
    if (!solvingImpedance) {
      return;
    }
    StackupProfile stackup = resolveStackupProfile(settings.stackupProfile, board);
    logUnsupportedInnerLayers(board);

    if (FeatureFlagsSettings.isDiffPairRoutingEnabled()
        && settings.isAutoDetectDiffPairsEnabled()) {
      TuningRuleAdvisor.detectAndApplyMissingPairs(board.rules, board.communication, stackup);
    }

    if (targetZdiff != null) {
      if (!Double.isFinite(targetZdiff) || targetZdiff <= 0.0) {
        FRLogger.warn(
            "Ignoring router.diff_pair_target_impedance_ohms because it must be"
                + " positive: "
                + targetZdiff);
      } else if (board.rules.differentialPairs != null) {
        List<DifferentialPair> pairs = new ArrayList<>(board.rules.differentialPairs.all());
        for (DifferentialPair pair : pairs) {
          var advice =
              TuningRuleAdvisor.evaluatePair(
                  board.rules, board.communication, pair, stackup, targetZdiff);
          TuningRuleAdvisor.applyPairOverride(
              board.rules,
              board.communication,
              pair,
              stackup,
              targetZdiff,
              advice.gapUm(),
              advice.maxSkewUm());
        }
      }
    }
  }

  static StackupProfile resolveStackupProfile(String profileName, RoutingBoard board) {
    if (profileName != null) {
      String normalized = profileName.trim().toLowerCase(java.util.Locale.ROOT);
      if (normalized.equals("2layer") || normalized.equals("2-layer")) {
        return logAssumedPreset(StackupProfile.TWO_LAYER_FR4, "router.stackup_profile=2layer");
      }
      if (normalized.equals("4layer") || normalized.equals("4-layer")) {
        return logAssumedPreset(StackupProfile.FOUR_LAYER_FR4, "router.stackup_profile=4layer");
      }
      if (normalized.equals("6layer") || normalized.equals("6-layer")) {
        return logAssumedPreset(
            StackupProfile.SIX_LAYER_HIGH_SPEED, "router.stackup_profile=6layer");
      }
      if (!normalized.equals("auto")) {
        FRLogger.warn(
            "Unrecognized router.stackup_profile '"
                + profileName
                + "'; falling back to board stackup or inferred default.");
      }
    }
    BoardPhysicalStackup physical =
        board != null && board.rules != null ? board.rules.getPhysicalStackup() : null;
    if (physical != null && physical.isPresent()) {
      BoardPhysicalStackup.LayerProfile layerProfile = physical.preferredMicrostripProfile();
      if (layerProfile.kind() == BoardPhysicalStackup.LineKind.MICROSTRIP
          && layerProfile.profile() != null) {
        if (layerProfile.assumedEr()) {
          FRLogger.info(
              "Impedance stackup uses board dielectric thickness with assumed values:"
                  + " "
                  + layerProfile.profile().assumedValuesSummary()
                  + ".");
        }
        return layerProfile.profile();
      }
      FRLogger.warn(
          "Board stackup cannot supply a microstrip profile ("
              + layerProfile.detail()
              + "); falling back to inferred default.");
    }
    StackupProfile inferred =
        StackupProfile.inferDefault(
            board != null && board.rules != null ? board.rules.getLayerStructure() : null);
    return logAssumedPreset(inferred, "no explicit stackup_profile and no usable board stackup");
  }

  private static StackupProfile logAssumedPreset(StackupProfile profile, String reason) {
    FRLogger.info(
        "Impedance calculation assumes "
            + profile.assumedValuesSummary()
            + " ("
            + reason
            + ", preset "
            + profile.name()
            + ").");
    return profile;
  }

  private static void logUnsupportedInnerLayers(RoutingBoard board) {
    if (board == null || board.rules == null || board.rules.getPhysicalStackup() == null) {
      return;
    }
    for (BoardPhysicalStackup.LayerProfile profile :
        board.rules.getPhysicalStackup().layerProfiles()) {
      if (profile.kind() == BoardPhysicalStackup.LineKind.STRIPLINE) {
        FRLogger.info("Impedance solver: " + profile.detail() + ".");
      }
    }
  }
}
