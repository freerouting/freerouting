package app.freerouting.gui.windows.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.util.TextManager;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("gui")
class LengthTuningUiTest {

  private static RoutingBoard createBoard() {
    Layer[] layers = {
      new Layer("F.Cu", true, 0.0),
      new Layer("In1.Cu", false, 0.2),
      new Layer("In2.Cu", false, 1.4),
      new Layer("B.Cu", true, 1.6)
    };
    LayerStructure ls = new LayerStructure(layers);
    ClearanceMatrix cm = ClearanceMatrix.getDefaultInstance(ls, 1500);
    BoardRules rules = new BoardRules(ls, cm);
    rules.createDefaultNetClass();
    Communication comm =
        new Communication(
            Unit.MM,
            10_000,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new app.freerouting.io.CoordinateTransform(1.0, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    return new RoutingBoard(
        new IntBox(0, 0, 2_000_000, 2_000_000),
        ls,
        new PolylineShape[] {TileShape.getInstance(0, 0, 2_000_000, 2_000_000)},
        1,
        rules,
        comm);
  }

  private static CoordinateTransform mmTransform() {
    return new CoordinateTransform(1.0, Unit.MM, 1.0 / 10_000.0, Unit.MM);
  }

  @Test
  void lengthUiUnitsParsesAndFormatsWithRootLocale() {
    assertEquals(1.25, LengthUiUnits.parsePositive("1,25"), 1e-9);
    assertEquals(0.125, LengthUiUnits.parseNonNegative("0,125"), 1e-9);
    assertEquals(1.5, LengthUiUnits.parseNonNegative("1,500"), 1e-9);
    assertEquals(1_000_000.0, LengthUiUnits.parseNonNegative("1,000,000"), 1e-9);
    assertEquals(1200.5, LengthUiUnits.parseNonNegative("1,200.5"), 1e-9);
    assertEquals(1200.5, LengthUiUnits.parseNonNegative("1.200,5"), 1e-9);
    assertNull(LengthUiUnits.parsePositive("-3"));
    assertNull(LengthUiUnits.parseNonNegative("-"));
    assertEquals(0.0, LengthUiUnits.parseNonNegative(""), 1e-9);
    assertNull(LengthUiUnits.parseNonNegative("1e300"));
    assertEquals("1.250", LengthUiUnits.formatLength(1.25));
    assertEquals("", LengthUiUnits.formatEditable(0.0));
    assertEquals("-", LengthUiUnits.formatLength(0.0));
    assertEquals("90.0 Ω", LengthUiUnits.formatOhms(90.0));
    assertEquals("2.50 ps", LengthUiUnits.formatPs(2.5));

    RoutingBoard board = createBoard();
    assertNull(
        LengthUiUnits.parseNonNegativeLength("99999999", board.communication, mmTransform()));
    assertEquals(
        "µm",
        LengthUiUnits.userUnitLabel(new CoordinateTransform(1.0, Unit.UM, 1.0 / 10.0, Unit.UM)));
  }

  @Test
  void controllerKeepsSingleNetTabScopedAndSupportsPatternsAndPresets() {
    RoutingBoard board = createBoard();
    for (int i = 0; i < 8; i++) {
      board.rules.nets.add("DDR_D" + i, 1, false);
    }
    Net usbP = board.rules.nets.add("USB_P", 1, false);
    Net usbN = board.rules.nets.add("USB_N", 1, false);
    board.rules.nets.add("SPI_CLK", 1, false);
    board.rules.nets.add("SPI_MOSI", 1, false);

    LengthTuningUiController ctrl = new LengthTuningUiController(board, mmTransform());

    // Unconstrained nets never clutter the Single Nets tab.
    assertTrue(ctrl.buildSingleNetRows().isEmpty());

    // Constrain one net explicitly.
    ctrl.setNetLengthConstraint("SPI_CLK", 5.0, 15.0);
    var singleRows = ctrl.buildSingleNetRows();
    assertEquals(1, singleRows.size());
    assertEquals("SPI_CLK", singleRows.get(0).netName());

    // Wildcard, range, and regex matching for matched groups.
    assertEquals(8, ctrl.findMatchingNetNames("DDR_D*").size());
    assertEquals(4, ctrl.findMatchingNetNames("DDR_D[0-3]").size());
    assertEquals(2, ctrl.findMatchingNetNames("/^SPI_.+$/").size());

    // Search sorts alphabetically BEFORE capping and reports total matches.
    var searchResult = ctrl.searchNetsDetailed("", 3);
    assertEquals(3, searchResult.hits().size());
    assertTrue(searchResult.totalMatches() >= 12);
    assertEquals("DDR_D0", searchResult.hits().get(0).netName());

    // Pattern validation rejects empty regex and invalid syntax explicitly.
    assertFalse(LengthTuningUiController.compilePatternDetailed("//").isValid());
    assertFalse(LengthTuningUiController.compilePatternDetailed("/[unclosed/").isValid());

    // Auto-detect and apply impedance preset to differential pair.
    List<DifferentialPair> detected = ctrl.autoDetectMissingPairs("4layer");
    assertEquals(1, detected.size());
    // Diff-pair legs carrying only auto-propagated 3W meander constraints must NOT pollute Single
    // Nets!
    assertEquals(1, ctrl.buildSingleNetRows().size());
    assertEquals("SPI_CLK", ctrl.buildSingleNetRows().get(0).netName());

    var origClass = board.rules.appendNetClass("HIGH_SPEED");
    usbP.setClass(origClass);
    usbN.setClass(origClass);
    var preset = LengthTuningUiController.DIFF_PAIR_PRESETS.get(0);
    ctrl.applyPairPreset(detected.get(0), preset, "4layer");
    // Refreshing on the same board must preserve sessionTargetZdiff.
    ctrl.updateBoard(board, mmTransform());
    var pairRows = ctrl.buildPairRows("4layer");
    assertEquals(1, pairRows.size());
    assertEquals(90.0, pairRows.get(0).targetZdiffOhms(), 1e-6);
    assertTrue(pairRows.get(0).coupled());
    assertEquals("USB_P", pairRows.get(0).posNetName());
    assertEquals("USB_N", pairRows.get(0).negNetName());

    // Setting gap to 0 explicitly uncouples the pair instead of clamping to DRC floor.
    ctrl.applyPairGap(pairRows.get(0).pair(), 0.0, "4layer");
    assertFalse(ctrl.buildPairRows("4layer").get(0).coupled());

    // Setting Zdiff Target preserves 0 maxSkew (no silent 0.5 mm invented).
    ctrl.applyPairMaxSkew(ctrl.buildPairRows("4layer").get(0).pair(), 0.0);
    ctrl.applyPairTargetZdiff(ctrl.buildPairRows("4layer").get(0).pair(), 100.0, "4layer");
    assertEquals(0.0, ctrl.buildPairRows("4layer").get(0).maxSkewUser(), 1e-6);

    // Clear Zdiff restores original non-default class.
    ctrl.clearPairImpedanceOverride(ctrl.buildPairRows("4layer").get(0).pair());
    assertNull(board.rules.netClasses.get("fr_diff_USB"));
    assertEquals("HIGH_SPEED", usbP.getNetClass().getName());

    // Re-apply width override to verify DiffPairsTableModel updateUnitLabel & editable state.
    ctrl.applyPairWidth(ctrl.buildPairRows("4layer").get(0).pair(), 0.25);
    assertNotNull(board.rules.netClasses.get("fr_diff_USB"));

    // Opt-in bus suggestions work and respect dismissal.
    var suggestions = ctrl.suggestBusGroups();
    assertFalse(suggestions.isEmpty());
    ctrl.acceptSuggestedGroup(suggestions.get(0));
    assertEquals(1, ctrl.buildGroupRows().size());

    // Table models expose inline editing cleanly and update unit headers dynamically.
    DiffPairsTableModel pairsModel = new DiffPairsTableModel("mm");
    pairsModel.setRows(ctrl.buildPairRows("4layer"));
    assertEquals(1, pairsModel.getRowCount());
    assertEquals("USB", pairsModel.getValueAt(0, DiffPairsTableModel.COL_BASE_NAME));
    assertTrue(pairsModel.updateUnitLabel("mil"));
    assertEquals("Width (mil)", pairsModel.getColumnName(DiffPairsTableModel.COL_WIDTH));
    assertTrue(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_ZDIFF_TARGET));
    assertTrue(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_WIDTH));
    assertTrue(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_GAP));
    assertTrue(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_MAX_SKEW));
    assertFalse(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_NETS));
    assertFalse(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_ZDIFF_EST));
    assertFalse(pairsModel.isCellEditable(0, DiffPairsTableModel.COL_STATUS));

    ctrl.setGroupMatchMode(
        ctrl.buildGroupRows().get(0).group(), LengthTuningUiController.GroupMatchMode.DELAY_PS);
    assertEquals(
        LengthTuningUiController.GroupMatchMode.DELAY_PS, ctrl.buildGroupRows().get(0).mode());

    MatchedGroupsTableModel groupsModel = new MatchedGroupsTableModel("mm");
    groupsModel.setRows(ctrl.buildGroupRows());
    assertEquals(1, groupsModel.getRowCount());
    assertTrue(groupsModel.isCellEditable(0, MatchedGroupsTableModel.COL_MODE));
    assertTrue(groupsModel.isCellEditable(0, MatchedGroupsTableModel.COL_TOLERANCE));
    assertTrue(groupsModel.isCellEditable(0, MatchedGroupsTableModel.COL_TARGET));
    assertFalse(groupsModel.isCellEditable(0, MatchedGroupsTableModel.COL_MEMBERS));

    SingleNetLengthTableModel netsModel = new SingleNetLengthTableModel("mm");
    netsModel.setRows(singleRows);
    assertEquals(1, netsModel.getRowCount());
    assertEquals("SPI_CLK", netsModel.getValueAt(0, SingleNetLengthTableModel.COL_NET));
    assertTrue(netsModel.isCellEditable(0, SingleNetLengthTableModel.COL_MIN));
    assertTrue(netsModel.isCellEditable(0, SingleNetLengthTableModel.COL_MAX));
    assertFalse(netsModel.isCellEditable(0, SingleNetLengthTableModel.COL_ROUTED));

    // Exclude suppresses pair permanently and updateBoard(newBoard) clears session state.
    assertTrue(ctrl.excludePair(ctrl.buildPairRows("4layer").get(0).pair()));
    assertTrue(ctrl.hasAnyExclusions());
    assertTrue(ctrl.buildPairRows("4layer").isEmpty());
    assertTrue(board.rules.differentialPairs.isExcluded("USB", usbP, usbN));
    assertTrue(board.rules.differentialPairs.isExcluded("OTHER", usbP, usbN));
    Net spiClk = ctrl.findPrimaryNet("SPI_CLK");
    Net spiMosi = ctrl.findPrimaryNet("SPI_MOSI");
    assertFalse(board.rules.differentialPairs.isExcluded("OTHER", spiClk, spiMosi));
  }

  @Test
  void windowLengthViolationsCollectsUnevaluableTimeDomainRuleWithoutCrashing() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("CLK_P", 1, false);
    Net neg = board.rules.nets.add("CLK_N", 1, false);
    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "CLK", 0.0, 0.0, 0.0, 5.0));

    DesignRulesChecker drc = new DesignRulesChecker(board, null);
    TextManager tm = new TextManager(WindowLengthViolations.class, Locale.ENGLISH);
    var collected = WindowLengthViolations.collectViolations(drc, board, mmTransform(), tm);
    assertNotNull(collected);
  }
}
