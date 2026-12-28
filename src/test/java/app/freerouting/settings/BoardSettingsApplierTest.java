package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.core.BoardSettingsApplier;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import org.junit.jupiter.api.Test;

/**
 * Verifies nullability invariants, CLI priority layering, and {@link BoardSettingsApplier}
 * integration with {@code TuningRuleAdvisor} and {@code ImpedanceSolver}.
 */
class BoardSettingsApplierTest {

  private static RoutingBoard createFourLayerBoard() {
    Layer[] layers = {
      new Layer("F.Cu", true, 0.0),
      new Layer("In1.Cu", false, 0.2),
      new Layer("In2.Cu", false, 1.4),
      new Layer("B.Cu", true, 1.6)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 1500);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();
    return new RoutingBoard(
        new IntBox(0, 0, 2000000, 2000000),
        layerStructure,
        new PolylineShape[] {TileShape.getInstance(0, 0, 2000000, 2000000)},
        1,
        boardRules,
        new Communication());
  }

  @Test
  void newRouterSettingsHasNullAdvisorFields() {
    RouterSettings settings = new RouterSettings();
    assertNull(settings.autoDetectDiffPairs);
    assertNull(settings.diffPairTargetImpedanceOhms);
    assertNull(settings.stackupProfile);
  }

  @Test
  void defaultSettingsProvideFallbackAdvisorValues() {
    RouterSettings defaults = new DefaultSettings().getSettings();
    assertFalse(defaults.isAutoDetectDiffPairsEnabled());
    assertNull(defaults.diffPairTargetImpedanceOhms);
    assertEquals("auto", defaults.stackupProfile);
  }

  @Test
  void cliFlagsLayerOverDefaultsViaSettingsMerger() {
    String[] args = {
      "--router.auto_detect_diff_pairs=true",
      "--router.diff_pair_target_impedance_ohms=90",
      "--router.stackup_profile=4layer"
    };
    SettingsMerger merger = new SettingsMerger();
    merger.addOrReplaceSources(new DefaultSettings(), new CliSettings(args));
    RouterSettings merged = merger.merge();

    assertTrue(merged.isAutoDetectDiffPairsEnabled());
    assertEquals(90.0, merged.diffPairTargetImpedanceOhms, 1e-9);
    assertEquals("4layer", merged.stackupProfile);
  }

  @Test
  void boardSettingsApplierDetectsPairsAndSolvesImpedanceIntoDedicatedNetClass() {
    RoutingBoard board = createFourLayerBoard();
    Net usbP = board.rules.nets.add("USB_P", 1, false);
    Net usbN = board.rules.nets.add("USB_N", 1, false);
    Net reset = board.rules.nets.add("RESET", 1, false);
    NetClass defaultClass = board.rules.getDefaultNetClass();
    int origDefaultHw = defaultClass.getTraceHalfWidth(0);

    String[] args = {
      "--router.auto_detect_diff_pairs=true",
      "--router.diff_pair_target_impedance_ohms=90",
      "--router.stackup_profile=4layer"
    };
    SettingsMerger merger = new SettingsMerger();
    merger.addOrReplaceSources(new DefaultSettings(), new CliSettings(args));

    RoutingJob job = new RoutingJob();
    job.routerSettings = merger.merge();

    app.freerouting.settings.GlobalSettings globalSettings =
        app.freerouting.settings.GlobalSettings.current();
    boolean createdGlobal = globalSettings == null;
    if (createdGlobal) {
      globalSettings = new app.freerouting.settings.GlobalSettings();
      app.freerouting.Freerouting.globalSettings = globalSettings;
    }
    boolean previousFlag = globalSettings.featureFlags.diffPairRouting;
    globalSettings.featureFlags.diffPairRouting = true;
    try {
      new BoardSettingsApplier().applyAll(board, job);
    } finally {
      globalSettings.featureFlags.diffPairRouting = previousFlag;
      if (createdGlobal) {
        app.freerouting.Freerouting.globalSettings = null;
      }
    }

    DifferentialPair usb = board.rules.differentialPairs.get("USB");
    assertNotNull(usb);
    assertTrue(usb.hasCoupledSpacing());
    assertNotSame(defaultClass, usbP.getNetClass());
    assertEquals(usbP.getNetClass(), usbN.getNetClass());
    assertEquals(defaultClass, reset.getNetClass());
    assertEquals(origDefaultHw, defaultClass.getTraceHalfWidth(0));
    assertNotNull(usbP.getExplicitMeanderConstraint());
    assertTrue(usbP.getExplicitMeanderConstraint().hasSpacing());
  }
}
