package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.io.BoardReadResult;
import app.freerouting.rules.Net;
import app.freerouting.settings.GlobalSettings;
import java.io.StringReader;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Places the JSON that the IPC reader must emit for rotated and back-side footprints, then compares
 * every finished pin with the KiCad pad centre, bounding box and net.
 */
class KiCadRotatedPadPlacementTest {

  private static final double TOLERANCE_MM = 0.001;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void rotatedAndBackSidePadsMatchKiCad() {
    BoardReadResult result =
        KiCadJsonReader.readBoard(new StringReader(correctedReaderJson()), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    double resolution = board.communication.resolution;

    assertPad(board, resolution, "F0", "1", 31.0, 10.0, 0.6, 0.3, "NET_A");
    assertPad(board, resolution, "F0", "2", 30.0, 11.0, 0.4, 0.8, "NET_B");
    assertPad(board, resolution, "F45", "1", 50.707107, 9.292893, 0.636396, 0.636396, "NET_A");
    assertPad(board, resolution, "F45", "2", 50.707107, 10.707107, 0.848528, 0.848528, "NET_B");
    assertPad(board, resolution, "F90", "1", 70.0, 9.0, 0.3, 0.6, "NET_A");
    assertPad(board, resolution, "F90", "2", 71.0, 10.0, 0.8, 0.4, "NET_B");
    assertPad(board, resolution, "F180", "1", 89.0, 10.0, 0.6, 0.3, "NET_A");
    assertPad(board, resolution, "F180", "2", 90.0, 9.0, 0.4, 0.8, "NET_B");
    assertPad(board, resolution, "F270", "1", 10.0, 31.0, 0.3, 0.6, "NET_A");
    assertPad(board, resolution, "F270", "2", 9.0, 30.0, 0.8, 0.4, "NET_B");
    assertPad(board, resolution, "B0", "1", 29.0, 30.0, 0.6, 0.3, "NET_A");
    assertPad(board, resolution, "B0", "2", 30.0, 31.0, 0.4, 0.8, "NET_B");
    assertPad(board, resolution, "B45", "1", 49.292893, 29.292893, 0.636396, 0.636396, "NET_A");
    assertPad(board, resolution, "B45", "2", 49.292893, 30.707107, 0.848528, 0.848528, "NET_B");
    assertPad(board, resolution, "B90", "1", 70.0, 29.0, 0.3, 0.6, "NET_A");
    assertPad(board, resolution, "B90", "2", 69.0, 30.0, 0.8, 0.4, "NET_B");
    assertPad(board, resolution, "B180", "1", 91.0, 30.0, 0.6, 0.3, "NET_A");
    assertPad(board, resolution, "B180", "2", 90.0, 29.0, 0.4, 0.8, "NET_B");
    assertPad(board, resolution, "B270", "1", 10.0, 51.0, 0.3, 0.6, "NET_A");
    assertPad(board, resolution, "B270", "2", 11.0, 50.0, 0.8, 0.4, "NET_B");
  }

  @Test
  void omittedPadRotationKeepsTheOldDefault() {
    String json =
        """
        {
          "unit": "MM",
          "resolution": 10000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "nets": [{"id": 1, "name": "NET_A", "className": "Default", "containsPlane": false}],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 20.0, "y": 0.0},
              {"x": 20.0, "y": 20.0},
              {"x": 0.0, "y": 20.0}
            ],
            "clearance": 0.5
          },
          "components": [
            {
              "reference": "R1",
              "value": "R",
              "footprint": "Test:Pad",
              "position": {"x": 10.0, "y": 10.0},
              "rotation": 0.0,
              "layer": "F.Cu",
              "pads": [
                {
                  "name": "1",
                  "netName": "NET_A",
                  "shape": "rect",
                  "size": {"x": 0.6, "y": 0.3},
                  "offset": {"x": 1.0, "y": 0.0},
                  "layers": ["F.Cu"]
                }
              ]
            }
          ]
        }
        """;
    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    assertPad(board, board.communication.resolution, "R1", "1", 11.0, 10.0, 0.6, 0.3, "NET_A");
  }

  private static void assertPad(
      RoutingBoard board,
      double resolution,
      String ref,
      String pinName,
      double kicadX,
      double kicadY,
      double bboxW,
      double bboxH,
      String netName) {
    Pin pin = findPin(board, ref, pinName);
    assertNotNull(pin, ref + "-" + pinName);
    FloatPoint center = pin.getCenter().toFloat();
    double measuredX = center.x / resolution;
    double measuredY = -center.y / resolution;
    IntBox box = pin.getShape(0).boundingBox();
    double measuredW = box.width() / resolution;
    double measuredH = box.height() / resolution;
    String measuredNet = "";
    if (pin.netCount() > 0 && pin.getNetNumber(0) > 0) {
      Net net = board.rules.nets.get(pin.getNetNumber(0));
      if (net != null) {
        measuredNet = net.name;
      }
    }
    String label = ref + "-" + pinName;
    assertEquals(kicadX, measuredX, TOLERANCE_MM, label + " centre X");
    assertEquals(kicadY, measuredY, TOLERANCE_MM, label + " centre Y");
    assertEquals(bboxW, measuredW, TOLERANCE_MM, label + " width");
    assertEquals(bboxH, measuredH, TOLERANCE_MM, label + " height");
    assertEquals(netName, measuredNet, label + " net");
  }

  private static Pin findPin(RoutingBoard board, String ref, String pinName) {
    for (Pin pin : board.getPins()) {
      if (ref.equals(pin.componentName()) && pinName.equals(pin.name())) {
        return pin;
      }
    }
    return null;
  }

  private static String correctedReaderJson() {
    StringBuilder json = new StringBuilder();
    json.append(
        """
        {
          "designName": "pads",
          "unit": "MM",
          "resolution": 10000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "nets": [
            {"id": 1, "name": "NET_A", "className": "Default", "containsPlane": false},
            {"id": 2, "name": "NET_B", "className": "Default", "containsPlane": false}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 120.0, "y": 0.0},
              {"x": 120.0, "y": 80.0},
              {"x": 0.0, "y": 80.0}
            ],
            "clearance": 0.5
          },
          "components": [
        """);
    appendComponent(json, "F0", 30.0, 10.0, 0.0, "F.Cu", false);
    json.append(',');
    appendComponent(json, "F45", 50.0, 10.0, 45.0, "F.Cu", false);
    json.append(',');
    appendComponent(json, "F90", 70.0, 10.0, 90.0, "F.Cu", false);
    json.append(',');
    appendComponent(json, "F180", 90.0, 10.0, 180.0, "F.Cu", false);
    json.append(',');
    appendComponent(json, "F270", 10.0, 30.0, -90.0, "F.Cu", false);
    json.append(',');
    appendComponent(json, "B0", 30.0, 30.0, 180.0, "B.Cu", true);
    json.append(',');
    appendComponent(json, "B45", 50.0, 30.0, 135.0, "B.Cu", true);
    json.append(',');
    appendComponent(json, "B90", 70.0, 30.0, 90.0, "B.Cu", true);
    json.append(',');
    appendComponent(json, "B180", 90.0, 30.0, 0.0, "B.Cu", true);
    json.append(',');
    appendComponent(json, "B270", 10.0, 50.0, -90.0, "B.Cu", true);
    json.append(
        """
          ]
        }
        """);
    return json.toString();
  }

  private static void appendComponent(
      StringBuilder json,
      String ref,
      double x,
      double y,
      double rotation,
      String layer,
      boolean back) {
    double pad1x = back ? -1.0 : 1.0;
    double pad2y = back ? -1.0 : 1.0;
    double pad2rot = back ? -90.0 : 90.0;
    json.append(
        String.format(
            Locale.ROOT,
            """
            {
              "reference": "%s",
              "value": "%s",
              "footprint": "Test:TwoPad",
              "position": {"x": %.6f, "y": %.6f},
              "rotation": %.4f,
              "layer": "%s",
              "pads": [
                {
                  "name": "1",
                  "netName": "NET_A",
                  "shape": "rect",
                  "size": {"x": 0.6, "y": 0.3},
                  "offset": {"x": %.6f, "y": 0.0},
                  "rotation": 0.0,
                  "layers": ["%s"]
                },
                {
                  "name": "2",
                  "netName": "NET_B",
                  "shape": "rect",
                  "size": {"x": 0.8, "y": 0.4},
                  "offset": {"x": 0.0, "y": %.6f},
                  "rotation": %.4f,
                  "layers": ["%s"]
                }
              ]
            }
            """,
            ref,
            ref,
            x,
            y,
            rotation,
            layer,
            pad1x,
            layer,
            pad2y,
            pad2rot,
            layer));
  }
}
