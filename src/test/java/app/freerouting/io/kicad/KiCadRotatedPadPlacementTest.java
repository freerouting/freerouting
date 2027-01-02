package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.rules.Net;
import app.freerouting.settings.GlobalSettings;
import java.io.StringReader;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Places the JSON that the IPC reader must emit for rotated and back-side footprints, then compares
 * every finished pin with the KiCad pad centre, bounding box, net and layer.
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
  void padsStayOnTheBoardLayerTheyName() {
    BoardReadResult result =
        KiCadJsonReader.readBoard(new StringReader(correctedReaderJson()), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    assertEquals(20, board.getPins().size());
    for (String angle : new String[] {"0", "45", "90", "180", "270"}) {
      for (String pinName : new String[] {"1", "2"}) {
        assertLayer(board, "F" + angle, pinName, "F.Cu");
        assertLayer(board, "B" + angle, pinName, "B.Cu");
      }
    }
  }

  @Test
  void ownPadRotationOf30And45DegreesMatchesKiCadSizeAndDirection() {
    BoardReadResult result =
        KiCadJsonReader.readBoard(new StringReader(ownRotationReaderJson()), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    double resolution = board.communication.resolution;

    assertPadShape(
        board,
        resolution,
        "F0",
        "1",
        11.0,
        10.0,
        0.89282,
        0.74641,
        new double[][] {
          {10.55359, 10.026795},
          {11.24641, 9.626795},
          {11.44641, 9.973205},
          {10.75359, 10.373205}
        });
    assertPadShape(
        board,
        resolution,
        "F0",
        "2",
        10.0,
        11.0,
        0.848528,
        0.848528,
        new double[][] {
          {9.575736, 11.141421},
          {10.141421, 10.575736},
          {10.424264, 10.858579},
          {9.858579, 11.424264}
        });
    assertPadShape(
        board,
        resolution,
        "F45",
        "1",
        30.707107,
        9.292893,
        0.593426,
        0.876268,
        new double[][] {
          {30.410394, 9.6275},
          {30.617449, 8.854759},
          {31.00382, 8.958286},
          {30.796765, 9.731027}
        });
    assertPadShape(
        board,
        resolution,
        "F45",
        "2",
        30.707107,
        10.707107,
        0.4,
        0.8,
        new double[][] {
          {30.507107, 11.107107},
          {30.507107, 10.307107},
          {30.907107, 10.307107},
          {30.907107, 11.107107}
        });
    assertPadShape(
        board,
        resolution,
        "F90",
        "1",
        50.0,
        9.0,
        0.74641,
        0.89282,
        new double[][] {
          {50.026795, 9.44641},
          {49.626795, 8.75359},
          {49.973205, 8.55359},
          {50.373205, 9.24641}
        });
    assertPadShape(
        board,
        resolution,
        "F90",
        "2",
        51.0,
        10.0,
        0.848528,
        0.848528,
        new double[][] {
          {51.141421, 10.424264},
          {50.575736, 9.858579},
          {50.858579, 9.575736},
          {51.424264, 10.141421}
        });
    assertPadShape(
        board,
        resolution,
        "B0",
        "1",
        11.0,
        30.0,
        0.89282,
        0.74641,
        new double[][] {
          {10.75359, 29.626795},
          {11.44641, 30.026795},
          {11.24641, 30.373205},
          {10.55359, 29.973205}
        });
    assertPadShape(
        board,
        resolution,
        "B0",
        "2",
        10.0,
        29.0,
        0.848528,
        0.848528,
        new double[][] {
          {9.858579, 28.575736},
          {10.424264, 29.141421},
          {10.141421, 29.424264},
          {9.575736, 28.858579}
        });
    assertPadShape(
        board,
        resolution,
        "B45",
        "1",
        30.707107,
        29.292893,
        0.876268,
        0.593426,
        new double[][] {
          {30.268973, 29.203235},
          {31.041714, 28.99618},
          {31.145241, 29.382551},
          {30.3725, 29.589606}
        });
    assertPadShape(
        board,
        resolution,
        "B45",
        "2",
        29.292893,
        29.292893,
        0.8,
        0.4,
        new double[][] {
          {28.892893, 29.092893},
          {29.692893, 29.092893},
          {29.692893, 29.492893},
          {28.892893, 29.492893}
        });
    assertPadShape(
        board,
        resolution,
        "B90",
        "1",
        50.0,
        29.0,
        0.74641,
        0.89282,
        new double[][] {
          {49.626795, 29.24641},
          {50.026795, 28.55359},
          {50.373205, 28.75359},
          {49.973205, 29.44641}
        });
    assertPadShape(
        board,
        resolution,
        "B90",
        "2",
        49.0,
        30.0,
        0.848528,
        0.848528,
        new double[][] {
          {48.575736, 30.141421},
          {49.141421, 29.575736},
          {49.424264, 29.858579},
          {48.858579, 30.424264}
        });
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
    assertLayer(board, ref, pinName, ref.startsWith("B") ? "B.Cu" : "F.Cu");
    assertEquals(kicadX, measuredX, TOLERANCE_MM, label + " centre X");
    assertEquals(kicadY, measuredY, TOLERANCE_MM, label + " centre Y");
    assertEquals(bboxW, measuredW, TOLERANCE_MM, label + " width");
    assertEquals(bboxH, measuredH, TOLERANCE_MM, label + " height");
    assertEquals(netName, measuredNet, label + " net");
  }

  private static void assertLayer(
      RoutingBoard board, String ref, String pinName, String layerName) {
    String label = ref + "-" + pinName;
    Pin pin = findPin(board, ref, pinName);
    assertNotNull(pin, label);
    assertEquals(layerName, board.layerStructure.layers[pin.firstLayer()].name, label + " layer");
    assertEquals(layerName, board.layerStructure.layers[pin.lastLayer()].name, label + " layer");
  }

  private static void assertPadShape(
      RoutingBoard board,
      double resolution,
      String ref,
      String pinName,
      double kicadX,
      double kicadY,
      double bboxW,
      double bboxH,
      double[][] kicadCorners) {
    String netName = "1".equals(pinName) ? "NET_A" : "NET_B";
    assertPad(board, resolution, ref, pinName, kicadX, kicadY, bboxW, bboxH, netName);
    Pin pin = findPin(board, ref, pinName);
    Shape shape = pin.getShape(0);
    if (shape == null) {
      for (int layer = 0; layer < board.getLayerCount(); layer++) {
        shape = pin.getShape(layer);
        if (shape != null) {
          break;
        }
      }
    }
    assertNotNull(shape, ref + "-" + pinName + " shape");
    PolylineShape poly = (PolylineShape) shape;
    String label = ref + "-" + pinName;
    for (double[] corner : kicadCorners) {
      boolean matched = false;
      for (int i = 0; i < poly.borderLineCount(); i++) {
        FloatPoint measured = poly.cornerApprox(i);
        double measuredX = measured.x / resolution;
        double measuredY = -measured.y / resolution;
        if (Math.abs(measuredX - corner[0]) <= TOLERANCE_MM
            && Math.abs(measuredY - corner[1]) <= TOLERANCE_MM) {
          matched = true;
          break;
        }
      }
      assertTrue(matched, label + " corner " + corner[0] + "," + corner[1]);
    }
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
    double pad2rot = 90.0;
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

  private static String ownRotationReaderJson() {
    StringBuilder json = new StringBuilder();
    json.append(
        """
        {
          "designName": "pads-own-rotation",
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
              {"x": 80.0, "y": 0.0},
              {"x": 80.0, "y": 60.0},
              {"x": 0.0, "y": 60.0}
            ],
            "clearance": 0.5
          },
          "components": [
        """);
    appendOwnRotationComponent(json, "F0", 10.0, 10.0, 0.0, "F.Cu", false);
    json.append(',');
    appendOwnRotationComponent(json, "F45", 30.0, 10.0, 45.0, "F.Cu", false);
    json.append(',');
    appendOwnRotationComponent(json, "F90", 50.0, 10.0, 90.0, "F.Cu", false);
    json.append(',');
    appendOwnRotationComponent(json, "B0", 10.0, 30.0, 0.0, "B.Cu", true);
    json.append(',');
    appendOwnRotationComponent(json, "B45", 30.0, 30.0, 45.0, "B.Cu", true);
    json.append(',');
    appendOwnRotationComponent(json, "B90", 50.0, 30.0, 90.0, "B.Cu", true);
    json.append(
        """
          ]
        }
        """);
    return json.toString();
  }

  private static void appendOwnRotationComponent(
      StringBuilder json,
      String ref,
      double x,
      double y,
      double rotation,
      String layer,
      boolean back) {
    double pad1x = back ? -1.0 : 1.0;
    double pad2y = back ? -1.0 : 1.0;
    double pad1rot = 30.0;
    double pad2rot = 45.0;
    json.append(
        String.format(
            Locale.ROOT,
            """
            {
              "reference": "%s",
              "value": "%s",
              "footprint": "Test:OwnRot",
              "position": {"x": %.6f, "y": %.6f},
              "rotation": %.4f,
              "layer": "%s",
              "pads": [
                {
                  "name": "1",
                  "netName": "NET_A",
                  "shape": "rect",
                  "size": {"x": 0.8, "y": 0.4},
                  "offset": {"x": %.6f, "y": 0.0},
                  "rotation": %.4f,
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
            pad1rot,
            layer,
            pad2y,
            pad2rot,
            layer));
  }
}
