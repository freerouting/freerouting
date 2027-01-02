package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfBoardSetupTest {

  @Test
  void labelOverridesClassPerQuantity() {
    RoutingBoard board = load(boardDsn("/PA/RF_70R7_ARM1", "RF_145MHz_50R_5A3"));
    RfBoardSetup.apply(board, false, 20.0, null, false);
    Net net = board.rules.nets.get("/PA/RF_70R7_ARM1", 1);
    RfNetSpec spec = net.getEffectiveRfSpec();
    assertEquals(70.7, spec.impedanceOhm(), 1e-9);
    assertEquals(145.0e6, spec.frequencyHz(), 1e-6);
    assertEquals(5.3, spec.currentAmpere(), 1e-9);
    RfNetResult result = board.rules.getRfNetResults().get(0);
    assertEquals("label", result.impedanceSource());
    assertEquals("class", result.frequencySource());
    assertEquals("class", result.currentSource());
  }

  @Test
  void impedanceWidthStaysAndCurrentWarningIsRaised() {
    RoutingBoard board = load(boardDsn("ANT", "RF_145MHz_100R_3A7"));
    board.rules.setPhysicalStackup(fr4Stackup(1600.0, 4.4, 35.0));
    double originalWidth = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);

    List<RfNetResult> results = RfBoardSetup.apply(board, true, 20.0, null, false);
    Net net = board.rules.nets.get("ANT", 1);
    double width = classWidthUm(board, net, 0);
    assertEquals(630.0, width, 40.0);
    assertTrue(width > originalWidth);
    assertEquals(1, results.size());
    assertTrue(
        results.get(0).warnings().stream().anyMatch(text -> text.contains("estimated limit")));
    assertTrue(results.get(0).minimumWidthForCurrentUm() > width);
    assertEquals(width, classWidthUm(board, net, 0), 1e-6);
  }

  @Test
  void valuesAndStackupSurviveDeepCopy() {
    RoutingBoard board = load(boardDsn("ANT", "RF_145MHz_100R_3A7"));
    board.rules.setPhysicalStackup(fr4Stackup(1600.0, 4.4, 35.0));
    RfBoardSetup.apply(board, false, 20.0, null, false);

    RoutingBoard copy = board.deepCopy();
    Net net = copy.rules.nets.get("ANT", 1);
    assertNotNull(copy.rules.getPhysicalStackup());
    assertTrue(copy.rules.getPhysicalStackup().isPresent());
    assertEquals(100.0, net.getEffectiveRfSpec().impedanceOhm(), 1e-9);
    assertEquals(145.0e6, net.getNetClass().getRfSpec().frequencyHz(), 1e-6);
    assertEquals(3.7, net.getNetClass().getRfSpec().currentAmpere(), 1e-9);
  }

  @Test
  void groundCopperWarningUsesKiCadClearanceWhenVoltageIsOff() {
    RoutingBoard board = load(boardDsn("ANT", "RF_145MHz_100R"));
    board.rules.setPhysicalStackup(fr4Stackup(210.4, 4.4, 35.0));
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(
            true,
            List.of(new RfKiCadFillClearance.Zone("GND", List.of("F.Cu"), 200.0)),
            false,
            List.of(),
            Map.of("F.Cu", "F.Cu")));
    RfBoardSetup.apply(board, true, 20.0, null, false, false, "none", 1.0);
    RfNetResult result = board.rules.getRfNetResults().get(0);
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                text ->
                    text.contains("KiCad fill clearance")
                        && text.contains("0.200")
                        && text.contains("Custom rules were not read")));
  }

  @Test
  void groundCopperWarningIsAbsentWhenNoWidthWasCalculated() {
    RoutingBoard board = load(boardDsn("ANT", "RF_145MHz_100R"));
    board.rules.setPhysicalStackup(fr4Stackup(210.4, 4.4, 35.0));
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(
            true,
            List.of(new RfKiCadFillClearance.Zone("GND", List.of("F.Cu"), 200.0)),
            false,
            List.of(),
            Map.of()));
    RfBoardSetup.apply(board, false, 20.0, null, false, false, "none", 1.0);
    RfNetResult result = board.rules.getRfNetResults().get(0);
    assertFalse(result.warnings().stream().anyMatch(text -> text.contains("KiCad fill clearance")));
  }

  @Test
  void ignoreKeepsTheMicrostripWidthAndTheGroundWarning() {
    RoutingBoard board = twoLayerBoard();
    RfBoardSetup.apply(board, true, 20.0, null, false, false, "none", 1.0, "ignore");
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(356.0, width, 8.0);
    assertTrue(
        board.rules.getRfNetResults().get(0).warnings().stream()
            .anyMatch(text -> text.contains("KiCad fill clearance")));
  }

  @Test
  void autoWithoutAZoneKeepsTheMicrostripWidth() {
    RoutingBoard board = twoLayerBoard();
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(true, List.of(), false, List.of(), Map.of()));
    RfBoardSetup.apply(board, true, 20.0, null, false, false, "none", 1.0, "auto");
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(356.0, width, 8.0);
  }

  @Test
  void autoWithAZoneOnAnotherNetKeepsTheMicrostripWidth() {
    RoutingBoard board = twoLayerBoard();
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(
            true,
            List.of(
                new RfKiCadFillClearance.Zone("AGND", List.of("F.Cu"), 250.0),
                new RfKiCadFillClearance.Zone("GND", List.of("B.Cu"), 250.0)),
            false,
            List.of(),
            Map.of("F.Cu", "F.Cu", "B.Cu", "B.Cu")));
    RfBoardSetup.apply(board, true, 20.0, null, false, false, "none", 1.0, "auto");
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(356.0, width, 8.0);
  }

  @Test
  void autoUsesTheCoplanarWidthWhenTheGroundZoneMatchesThePlane() {
    RoutingBoard board = twoLayerBoard();
    RfBoardSetup.apply(board, true, 20.0, null, false, false, "none", 1.0, "auto");
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(341.0, width, 341.0 * 0.05);
    assertFalse(
        board.rules.getRfNetResults().get(0).warnings().stream()
            .anyMatch(text -> text.contains("impedance formula ignores")));
  }

  @Test
  void settingOffLeavesTheClassWidthUnchanged() {
    RoutingBoard board = load(boardDsn("ANT", "RF_145MHz_100R"));
    double original = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    RfBoardSetup.apply(board, false, 20.0, StackupProfile.TWO_LAYER_FR4, false);
    assertEquals(original, classWidthUm(board, board.rules.nets.get("ANT", 1), 0), 1e-6);
    assertFalse(board.rules.nets.get("ANT", 1).getNetClass().isInternalDerivedClass());
  }

  private static RoutingBoard load(String dsn) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static String boardDsn(String netName, String className) {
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
              (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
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
            (net %s (pins U1-1 U2-1))
            (class %s %s
            )
          )
        )
        """
        .formatted(netName, className, netName);
  }

  private static RoutingBoard twoLayerBoard() {
    String dsn =
        """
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
            (layer B.Cu
              (type signal)
              (property
                (index 1)
              )
            )
            (boundary
              (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
            )
            (rule
              (width 250)
              (clearance 250)
            )
          )
          (placement
            (component PAD
              (place U1 2000 5000 front 0)
              (place U2 8000 5000 front 0)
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
            (net GND)
            (class RF_145MHz_50R ANT
            )
          )
        )
        """;
    RoutingBoard board = load(dsn);
    board.rules.setPhysicalStackup(fr4Stackup(210.4, 4.3, 35.0));
    board.rules.setRfKiCadFillClearance(
        new RfKiCadFillClearance.Inputs(
            true,
            List.of(
                new RfKiCadFillClearance.Zone("GND", List.of("F.Cu"), 250.0),
                new RfKiCadFillClearance.Zone("GND", List.of("B.Cu"), 250.0)),
            true,
            List.of(),
            Map.of("F.Cu", "F.Cu", "B.Cu", "B.Cu")));
    return board;
  }

  private static BoardPhysicalStackup fr4Stackup(double heightUm, double er, double copperUm) {
    return new BoardPhysicalStackup(
        List.of(
            new BoardPhysicalStackup.CopperLayer("F.Cu", copperUm),
            new BoardPhysicalStackup.CopperLayer("B.Cu", copperUm)),
        List.of(
            new BoardPhysicalStackup.DielectricLayer(
                "dielectric 1",
                "core",
                List.of(new BoardPhysicalStackup.DielectricSublayer(heightUm, "FR4", er, 0.02)))));
  }

  private static double classWidthUm(RoutingBoard board, Net net, int layer) {
    int half = net.getNetClass().getTraceHalfWidth(layer);
    return PhysicalLengthUnits.boardToMm(2.0 * half, board.communication) * 1000.0;
  }
}
