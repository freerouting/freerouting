package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class RfVoltageClearanceTest {

  @Test
  void settingOffLeavesTheClearanceMatrixUnchanged() {
    RoutingBoard board = load(twoNetDsn("RF_50V", "SIG"));
    int before = board.rules.clearanceMatrix.getValue(1, 1, 0, false);
    RfBoardSetup.apply(board, false, 20.0, null, false, false, "none", 1.0);
    assertEquals(before, board.rules.clearanceMatrix.getValue(1, 1, 0, false));
    assertFalse(board.rules.nets.get("ANT", 1).getNetClass().isInternalDerivedClass());
    RfNetResult result = board.rules.getRfNetResults().get(0);
    assertEquals(50.0, result.peakVoltageVolt(), 1e-9);
    assertEquals(0.6, result.requiredSpacingMmByLayer()[0], 1e-6);
  }

  @Test
  void voltageClearanceThatRaisesNothingLeavesClassesAndMatrixUnchanged() {
    RoutingBoard board = load(twoNetDsn("RF_15V", "SIG"));
    int classCount = board.rules.clearanceMatrix.getClassCount();
    int netClassCount = board.rules.netClasses.count();
    int clearance = board.rules.clearanceMatrix.getValue(1, 1, 0, false);
    int rfClassBefore = board.rules.nets.get("ANT", 1).getNetClass().getTraceClearanceClass();
    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);

    assertEquals(classCount, board.rules.clearanceMatrix.getClassCount());
    assertEquals(netClassCount, board.rules.netClasses.count());
    assertEquals(clearance, board.rules.clearanceMatrix.getValue(1, 1, 0, false));
    assertEquals(
        rfClassBefore, board.rules.nets.get("ANT", 1).getNetClass().getTraceClearanceClass());
    assertFalse(board.rules.nets.get("ANT", 1).getNetClass().isInternalDerivedClass());
    assertEquals(0.1, board.rules.getRfNetResults().get(0).requiredSpacingMmByLayer()[0], 1e-6);
  }

  @Test
  void settingOnRaisesRfPairsAndKeepsALargerExistingClearance() {
    RoutingBoard board = load(twoNetDsn("RF_50V", "SIG"));
    int ordinary = ordinaryClass(board, "GND");
    board.rules.clearanceMatrix.setValue(1, 1, 0, boardUnits(board, 1.0));
    int ordinaryBefore = board.rules.clearanceMatrix.getValue(ordinary, ordinary, 0, false);

    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);

    Net rf = board.rules.nets.get("ANT", 1);
    Net signal = board.rules.nets.get("GND", 1);
    int rfClass = rf.getNetClass().getTraceClearanceClass();
    int signalClass = signal.getNetClass().getTraceClearanceClass();
    double rfToSignal =
        PhysicalLengthUnits.boardToMm(
            board.rules.clearanceMatrix.getValue(rfClass, signalClass, 0, false),
            board.communication);
    assertTrue(rfToSignal + 1.0e-6 >= 0.6);
    assertTrue(rfToSignal + 1.0e-6 >= 1.0);
    assertEquals(
        ordinaryBefore, board.rules.clearanceMatrix.getValue(ordinary, ordinary, 0, false));
    assertEquals("RF_50V", rf.getNetClass().getExportName());
    assertEquals("default", board.rules.clearanceClassExportName(rfClass));
  }

  @Test
  void printedKiCadRuleSeparatesRfPairsAndPutsTheStricterRuleLast() {
    RoutingBoard board = load(twoRfDsn());
    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);
    String text = null;
    for (RfNetResult result : board.rules.getRfNetResults()) {
      for (String warning : result.warnings()) {
        if (warning.contains(".kicad_dru")) {
          text = warning;
        }
      }
    }
    assertTrue(text != null && text.contains("A.hasNetclass("));
    assertTrue(text.contains("B.hasNetclass("));
    assertTrue(text.contains("KiCad 9.0"));
    int any = text.indexOf("_to_any");
    int rf = text.indexOf("_to_rf");
    assertTrue(any >= 0 && rf > any);
  }

  @Test
  void printedKiCadRuleIgnoresBoardEdgeClearance() {
    RoutingBoard board = load(twoNetDsn("RF_50V", "SIG"));
    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);
    Net rf = board.rules.nets.get("ANT", 1);
    int rfClass = rf.getNetClass().getTraceClearanceClass();
    int ordinary = ordinaryClass(board, "GND");
    double copperMm =
        PhysicalLengthUnits.boardToMm(
            board.rules.clearanceMatrix.getValue(rfClass, ordinary, 0, false), board.communication);
    assertTrue(board.rules.clearanceMatrix.appendClass("board_edge"));
    int edge = board.rules.clearanceMatrix.getNo("board_edge");
    int edgeUnits =
        (int) Math.ceil(PhysicalLengthUnits.mmToBoard(0.900, board.communication) - 1.0e-9);
    board.rules.clearanceMatrix.setValue(rfClass, edge, 0, edgeUnits);
    board.rules.clearanceMatrix.setValue(edge, rfClass, 0, edgeUnits);

    java.util.Map<Integer, Integer> rfClassByNet = new java.util.LinkedHashMap<>();
    rfClassByNet.put(rf.netNumber, rfClass);
    String text =
        RfVoltageClearance.kiCadRuleText(board, rf.getNetClass().getExportName(), rfClassByNet);
    assertTrue(text.contains(String.format(java.util.Locale.ROOT, "%.3fmm", copperMm)));
    assertFalse(text.contains("0.900mm"));
  }

  @Test
  void twoRfNetsUseTheSumOfThePeakVoltages() {
    RoutingBoard board = load(twoRfDsn());
    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);
    Net first = board.rules.nets.get("A", 1);
    Net second = board.rules.nets.get("B", 1);
    double spacing =
        PhysicalLengthUnits.boardToMm(
            board.rules.clearanceMatrix.getValue(
                first.getNetClass().getTraceClearanceClass(),
                second.getNetClass().getTraceClearanceClass(),
                0,
                false),
            board.communication);
    double expected =
        Ipc2221Spacing.spacingMm(
            first.getEffectiveRfSpec() == null
                ? 0.0
                : board.rules.getRfNetResults().get(0).peakVoltageVolt()
                    + board.rules.getRfNetResults().get(1).peakVoltageVolt(),
            false,
            Ipc2221Spacing.OuterCoating.NONE);
    assertEquals(expected, spacing, 0.02);
  }

  @Test
  void closeComponentPadsAreReportedWithoutAnException() {
    RoutingBoard board = load(closePadDsn());
    List<RfNetResult> results =
        RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);
    assertEquals(1, results.size());
    assertTrue(
        results.get(0).warnings().stream()
            .anyMatch(
                text ->
                    text.contains("U1")
                        && text.contains("required spacing")
                        && text.contains("does not lower the clearance")));
    assertTrue(
        results.get(0).warnings().stream()
            .anyMatch(
                text ->
                    text.contains("U1")
                        && text.contains("required spacing")
                        && text.contains("does not lower the clearance")),
        results.get(0).warnings().toString());
  }

  @Test
  void calculatedCurrentIsUsedByTheCurrentCheck() {
    RoutingBoard board = load(twoNetDsn("RF_145MHz_100R_1400W", "SIG"));
    List<RfNetResult> results = RfBoardSetup.apply(board, false, 20.0, null, false);
    assertEquals("calculated", results.get(0).currentSource());
    assertEquals(3.74, results.get(0).currentAmpere(), 0.01);
    assertTrue(
        results.get(0).warnings().stream().anyMatch(text -> text.contains("estimated limit")));
  }

  private static int ordinaryClass(RoutingBoard board, String netName) {
    return board.rules.nets.get(netName, 1).getNetClass().getTraceClearanceClass();
  }

  private static int boardUnits(RoutingBoard board, double millimeters) {
    return (int) Math.ceil(PhysicalLengthUnits.mmToBoard(millimeters, board.communication));
  }

  private static RoutingBoard load(String dsn) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static String twoNetDsn(String rfClass, String otherClass) {
    return """
    (pcb rf.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer F.Cu
          (type signal)
          (property
            (index 0)
          )
        )
        (boundary
          (path pcb 0  0 0  20000 0  20000 20000  0 20000  0 0)
        )
        (rule
          (width 250)
          (clearance 200)
        )
      )
      (placement
        (component PAD
          (place U1 2000 5000 front 0)
          (place U2 8000 5000 front 0)
          (place U3 2000 15000 front 0)
          (place U4 8000 15000 front 0)
        )
      )
      (library
        (image PAD
          (pin CirclePad_F_800_um 1 0 0)
        )
        (padstack CirclePad_F_800_um
          (shape (circle F.Cu 800))
          (attach off)
        )
      )
      (network
        (net ANT (pins U1-1 U2-1))
        (net GND (pins U3-1 U4-1))
        (class %s ANT
        )
        (class %s GND
        )
      )
    )
    """
        .formatted(rfClass, otherClass);
  }

  private static String twoRfDsn() {
    return """
    (pcb rf.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer F.Cu
          (type signal)
          (property
            (index 0)
          )
        )
        (boundary
          (path pcb 0  0 0  40000 0  40000 20000  0 20000  0 0)
        )
        (rule
          (width 250)
          (clearance 200)
        )
      )
      (placement
        (component PAD
          (place U1 2000 5000 front 0)
          (place U2 8000 5000 front 0)
          (place U3 2000 15000 front 0)
          (place U4 8000 15000 front 0)
        )
      )
      (library
        (image PAD
          (pin CirclePad_F_800_um 1 0 0)
        )
        (padstack CirclePad_F_800_um
          (shape (circle F.Cu 800))
          (attach off)
        )
      )
      (network
        (net A (pins U1-1 U2-1))
        (net B (pins U3-1 U4-1))
        (class RF_1400W_100R_SWR1 A
        )
        (class RF_1400W_100R_SWR1 B
        )
      )
    )
    """;
  }

  private static String closePadDsn() {
    return """
    (pcb rf.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer F.Cu
          (type signal)
          (property
            (index 0)
          )
        )
        (boundary
          (path pcb 0  0 0  20000 0  20000 20000  0 20000  0 0)
        )
        (rule
          (width 250)
          (clearance 200)
        )
      )
      (placement
        (component PAIR
          (place U1 5000 5000 front 0)
        )
        (component PAD
          (place U2 15000 5000 front 0)
          (place U3 15000 12000 front 0)
        )
      )
      (library
        (image PAIR
          (pin CirclePad_F_400_um 1 -400 0)
          (pin CirclePad_F_400_um 2 400 0)
        )
        (image PAD
          (pin CirclePad_F_400_um 1 0 0)
        )
        (padstack CirclePad_F_400_um
          (shape (circle F.Cu 400))
          (attach off)
        )
      )
      (network
        (net ANT (pins U1-1 U2-1))
        (net GND (pins U1-2 U3-1))
        (class RF_50V ANT
        )
        (class SIG GND
        )
      )
    )
    """;
  }
}
