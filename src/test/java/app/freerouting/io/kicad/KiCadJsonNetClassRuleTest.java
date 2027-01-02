package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.io.BoardReadResult;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.GlobalSettings;
import java.io.StringReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A plugin JSON board whose composite class names are the joined KiCad constituents. A custom rule
 * {@code A.hasNetclass('Power')} must apply to VCC and MIXED, and not to SIG.
 */
class KiCadJsonNetClassRuleTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void hasNetclassPowerAppliesToJoinedPowerClassesOnly() {
    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(pluginJson()), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();

    assertEquals("Power,Default", board.rules.nets.get("VCC", 1).getNetClass().getName());
    assertEquals("USB,Default", board.rules.nets.get("SIG", 1).getNetClass().getName());
    assertEquals("Power,USB,Default", board.rules.nets.get("MIXED", 1).getNetClass().getName());
    assertEquals("default", board.rules.nets.get("GND", 1).getNetClass().getName());

    int sigBefore = clearance(board, "SIG", "GND");
    int vccBefore = clearance(board, "VCC", "GND");
    int mixedBefore = clearance(board, "MIXED", "GND");

    KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "power"
              (condition "A.hasNetclass('Power')")
              (constraint clearance (min 0.8mm)))
            """,
            "power.kicad_dru"));

    int ruleClearance = 800; // 0.8 mm at resolution 1000
    assertEquals(ruleClearance, clearance(board, "VCC", "GND"));
    assertEquals(ruleClearance, clearance(board, "MIXED", "GND"));
    assertEquals(sigBefore, clearance(board, "SIG", "GND"));
    assertTrue(vccBefore < ruleClearance);
    assertTrue(mixedBefore < ruleClearance);
  }

  private static int clearance(RoutingBoard board, String firstNet, String secondNet) {
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    Pin first = pin(board, firstNet);
    Pin second = pin(board, secondNet);
    return matrix.getValue(first.clearanceClassIndex(), second.clearanceClassIndex(), 0, false);
  }

  private static Pin pin(RoutingBoard board, String netName) {
    for (Item item : board.getItems()) {
      if (item instanceof Pin pin && pin.netCount() > 0) {
        var net = board.rules.nets.get(pin.getNetNumber(0));
        if (net != null && netName.equals(net.name)) {
          return pin;
        }
      }
    }
    throw new AssertionError("pin on net " + netName + " not found");
  }

  private static String pluginJson() {
    return """
        {
          "designName": "live",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "netClasses": [
            {"name": "Default", "clearance": 0.2, "traceWidth": 0.2, "viaDiameter": 0.6, "viaDrill": 0.3, "netNames": ["GND"]},
            {"name": "Power", "clearance": 0.3, "traceWidth": 0.4, "viaDiameter": 0.8, "viaDrill": 0.4, "netNames": []},
            {"name": "USB", "clearance": 0.15, "traceWidth": 0.18, "viaDiameter": 0.6, "viaDrill": 0.3, "netNames": []},
            {"name": "Power,Default", "clearance": 0.3, "traceWidth": 0.4, "viaDiameter": 0.8, "viaDrill": 0.4, "netNames": ["VCC"]},
            {"name": "USB,Default", "clearance": 0.15, "traceWidth": 0.18, "viaDiameter": 0.6, "viaDrill": 0.3, "netNames": ["SIG"]},
            {"name": "Power,USB,Default", "clearance": 0.3, "traceWidth": 0.4, "viaDiameter": 0.8, "viaDrill": 0.4, "netNames": ["MIXED"]}
          ],
          "nets": [
            {"id": 1, "name": "GND", "className": "Default", "containsPlane": false},
            {"id": 2, "name": "VCC", "className": "Power,Default", "containsPlane": false},
            {"id": 3, "name": "SIG", "className": "USB,Default", "containsPlane": false},
            {"id": 4, "name": "MIXED", "className": "Power,USB,Default", "containsPlane": false}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 30.0, "y": 0.0},
              {"x": 30.0, "y": 20.0},
              {"x": 0.0, "y": 20.0}
            ],
            "clearance": 0.5
          },
          "components": [
            {"reference": "R1", "value": "1k", "footprint": "R", "position": {"x": 5.0, "y": 5.0}, "rotation": 0.0, "layer": "F.Cu",
              "pads": [{"name": "1", "netName": "VCC", "shape": "circle", "size": {"x": 1.5, "y": 1.5}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]},
            {"reference": "R2", "value": "1k", "footprint": "R", "position": {"x": 12.0, "y": 5.0}, "rotation": 0.0, "layer": "F.Cu",
              "pads": [{"name": "1", "netName": "SIG", "shape": "circle", "size": {"x": 1.5, "y": 1.5}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]},
            {"reference": "R3", "value": "1k", "footprint": "R", "position": {"x": 19.0, "y": 5.0}, "rotation": 0.0, "layer": "F.Cu",
              "pads": [{"name": "1", "netName": "MIXED", "shape": "circle", "size": {"x": 1.5, "y": 1.5}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]},
            {"reference": "R4", "value": "1k", "footprint": "R", "position": {"x": 26.0, "y": 5.0}, "rotation": 0.0, "layer": "F.Cu",
              "pads": [{"name": "1", "netName": "GND", "shape": "circle", "size": {"x": 1.5, "y": 1.5}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]}
          ]
        }
        """;
  }
}
