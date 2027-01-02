package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.rules.NetClass;
import app.freerouting.settings.GlobalSettings;
import java.io.StringReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KiCadJsonReaderTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void testParseValidKiCadJson() {
    String json =
        "{\n"
            + "  \"designName\": \"TestBoard\",\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"index\": 0, \"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"index\": 1, \"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"netClasses\": [\n"
            + "    {\n"
            + "      \"name\": \"Power\",\n"
            + "      \"clearance\": 0.25,\n"
            + "      \"traceWidth\": 0.5,\n"
            + "      \"viaDiameter\": 0.8,\n"
            + "      \"viaDrill\": 0.4,\n"
            + "      \"netNames\": [\"VCC\", \"GND\"]\n"
            + "    }\n"
            + "  ],\n"
            + "  \"nets\": [\n"
            + "    {\"id\": 1, \"name\": \"VCC\", \"className\": \"Power\", "
            + "\"containsPlane\": false},\n"
            + "    {\"id\": 2, \"name\": \"GND\", \"className\": \"Power\", "
            + "\"containsPlane\": true}\n"
            + "  ],\n"
            + "  \"outline\": {\n"
            + "    \"corners\": [\n"
            + "      {\"x\": 0.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 80.0},\n"
            + "      {\"x\": 0.0, \"y\": 80.0}\n"
            + "    ],\n"
            + "    \"clearance\": 0.5\n"
            + "  },\n"
            + "  \"components\": [\n"
            + "    {\n"
            + "      \"reference\": \"R1\",\n"
            + "      \"value\": \"10k\",\n"
            + "      \"footprint\": \"Resistor_SMD:R_0805_2012Metric\",\n"
            + "      \"position\": {\"x\": 10.0, \"y\": 20.0},\n"
            + "      \"rotation\": 0.0,\n"
            + "      \"layer\": \"F.Cu\",\n"
            + "      \"pads\": [\n"
            + "        {\n"
            + "          \"name\": \"1\",\n"
            + "          \"netName\": \"VCC\",\n"
            + "          \"shape\": \"rect\",\n"
            + "          \"size\": {\"x\": 1.2, \"y\": 1.4},\n"
            + "          \"offset\": {\"x\": -1.0, \"y\": 0.0},\n"
            + "          \"layers\": [\"F.Cu\"]\n"
            + "        },\n"
            + "        {\n"
            + "          \"name\": \"2\",\n"
            + "          \"netName\": \"GND\",\n"
            + "          \"shape\": \"rect\",\n"
            + "          \"size\": {\"x\": 1.2, \"y\": 1.4},\n"
            + "          \"offset\": {\"x\": 1.0, \"y\": 0.0},\n"
            + "          \"layers\": [\"F.Cu\"]\n"
            + "        }\n"
            + "      ]\n"
            + "    }\n"
            + "  ],\n"
            + "  \"traces\": [\n"
            + "    {\n"
            + "      \"id\": 1,\n"
            + "      \"netName\": \"VCC\",\n"
            + "      \"width\": 0.3,\n"
            + "      \"layerIndex\": 0,\n"
            + "      \"points\": [\n"
            + "        {\"x\": 5.0, \"y\": 10.0},\n"
            + "        {\"x\": 10.0, \"y\": 10.0}\n"
            + "      ]\n"
            + "    }\n"
            + "  ],\n"
            + "  \"vias\": [\n"
            + "    {\n"
            + "      \"id\": 1,\n"
            + "      \"netName\": \"GND\",\n"
            + "      \"position\": {\"x\": 15.0, \"y\": 15.0},\n"
            + "      \"diameter\": 0.8,\n"
            + "      \"drill\": 0.4,\n"
            + "      \"startLayerIndex\": 0,\n"
            + "      \"endLayerIndex\": 1\n"
            + "    }\n"
            + "  ],\n"
            + "  \"conductionAreas\": [\n"
            + "    {\n"
            + "      \"id\": 1,\n"
            + "      \"netName\": \"GND\",\n"
            + "      \"layerIndex\": 1,\n"
            + "      \"isObstacle\": false,\n"
            + "      \"polygon\": [\n"
            + "        {\"x\": 20.0, \"y\": 20.0},\n"
            + "        {\"x\": 40.0, \"y\": 20.0},\n"
            + "        {\"x\": 40.0, \"y\": 40.0},\n"
            + "        {\"x\": 20.0, \"y\": 40.0}\n"
            + "      ]\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    assertEquals(2, board.getLayerCount());
    assertEquals("F.Cu", board.layerStructure.layers[0].name);
    assertEquals(2, board.rules.nets.maxNetNumber());
    assertEquals("VCC", board.rules.nets.get(1).name);
    assertEquals("GND", board.rules.nets.get(2).name);
    assertTrue(board.rules.nets.get(2).containsPlane());
  }

  @Test
  void testParseKiCadJsonWithImplicitNets() {
    String json =
        "{\n"
            + "  \"designName\": \"TestImplicitBoard\",\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"index\": 0, \"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"index\": 1, \"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"netClasses\": [],\n"
            + "  \"nets\": [],\n" // empty nets list
            + "  \"outline\": {\n"
            + "    \"corners\": [\n"
            + "      {\"x\": 0.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 80.0},\n"
            + "      {\"x\": 0.0, \"y\": 80.0}\n"
            + "    ],\n"
            + "    \"clearance\": 0.5\n"
            + "  },\n"
            + "  \"components\": [\n"
            + "    {\n"
            + "      \"reference\": \"R1\",\n"
            + "      \"value\": \"10k\",\n"
            + "      \"footprint\": \"Resistor_SMD:R_0805_2012Metric\",\n"
            + "      \"position\": {\"x\": 10.0, \"y\": 20.0},\n"
            + "      \"rotation\": 0.0,\n"
            + "      \"layer\": \"F.Cu\",\n"
            + "      \"pads\": [\n"
            + "        {\n"
            + "          \"name\": \"1\",\n"
            + "          \"netName\": \"Net-(R1-Pad1)\",\n" // referenced net name
            + "          \"shape\": \"rect\",\n"
            + "          \"size\": {\"x\": 1.2, \"y\": 1.4},\n"
            + "          \"offset\": {\"x\": -1.0, \"y\": 0.0},\n"
            + "          \"layers\": [\"F.Cu\"]\n"
            + "        }\n"
            + "      ]\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    assertEquals(1, board.rules.nets.maxNetNumber());
    assertEquals("Net-(R1-Pad1)", board.rules.nets.get(1).name);
  }

  @Test
  void testParseKiCadJsonRegistersViaRules() {
    String json =
        "{\n"
            + "  \"designName\": \"TestViasBoard\",\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"index\": 0, \"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"index\": 1, \"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"netClasses\": [\n"
            + "    {\n"
            + "      \"name\": \"Power\",\n"
            + "      \"clearance\": 0.25,\n"
            + "      \"traceWidth\": 0.5,\n"
            + "      \"viaDiameter\": 0.8,\n"
            + "      \"viaDrill\": 0.4,\n"
            + "      \"netNames\": []\n"
            + "    }\n"
            + "  ],\n"
            + "  \"nets\": [],\n"
            + "  \"outline\": {\n"
            + "    \"corners\": [\n"
            + "      {\"x\": 0.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 80.0},\n"
            + "      {\"x\": 0.0, \"y\": 80.0}\n"
            + "    ],\n"
            + "    \"clearance\": 0.5\n"
            + "  },\n"
            + "  \"components\": []\n"
            + "}";

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    // Verify default via rules are created
    assertNotNull(board.rules.getDefaultViaRule());
    assertEquals(2, board.library.viaPadstackCount());

    // Verify NetClass via rule assignment
    assertNotNull(board.rules.netClasses.get("Power").getViaRule());
  }

  @Test
  void testParseKiCadJsonAppliesDefaultNetClassParameters() {
    String json =
        "{\n"
            + "  \"designName\": \"DefaultClassBoard\",\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"index\": 0, \"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"index\": 1, \"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"netClasses\": [\n"
            + "    {\n"
            + "      \"name\": \"Default\",\n"
            + "      \"clearance\": 0.254,\n"
            + "      \"traceWidth\": 0.4,\n"
            + "      \"viaDiameter\": 1.4,\n"
            + "      \"viaDrill\": 0.6,\n"
            + "      \"netNames\": []\n"
            + "    },\n"
            + "    {\n"
            + "      \"name\": \"Power\",\n"
            + "      \"clearance\": 0.25,\n"
            + "      \"traceWidth\": 0.5,\n"
            + "      \"viaDiameter\": 1.6,\n"
            + "      \"viaDrill\": 0.6,\n"
            + "      \"netNames\": []\n"
            + "    }\n"
            + "  ],\n"
            + "  \"nets\": [\n"
            + "    {\"id\": 1, \"name\": \"SIG1\", \"className\": \"Default\", "
            + "\"containsPlane\": false},\n"
            + "    {\"id\": 2, \"name\": \"VCC\", \"className\": \"Power\", "
            + "\"containsPlane\": false}\n"
            + "  ],\n"
            + "  \"outline\": {\n"
            + "    \"corners\": [\n"
            + "      {\"x\": 0.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 80.0},\n"
            + "      {\"x\": 0.0, \"y\": 80.0}\n"
            + "    ],\n"
            + "    \"clearance\": 0.5\n"
            + "  },\n"
            + "  \"components\": []\n"
            + "}";

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();

    assertEquals(2, board.rules.netClasses.count());
    assertNull(board.rules.netClasses.get("Default"));
    assertNull(board.rules.netClasses.get("kicad_default"));

    NetClass defaultClass = board.rules.getDefaultNetClass();
    assertEquals("default", defaultClass.getName());
    assertEquals(200, defaultClass.getTraceHalfWidth(0));
    assertEquals(1, defaultClass.getTraceClearanceClass());
    assertEquals(254, board.rules.clearanceMatrix.getValue(1, 1, 0, false));
    assertEquals("default", board.rules.nets.get("SIG1", 1).getNetClass().getName());
    assertEquals("Power", board.rules.nets.get("VCC", 1).getNetClass().getName());
    assertEquals(2, board.library.viaPadstackCount());
  }

  @Test
  void testParseNullReader() {
    BoardReadResult result = KiCadJsonReader.readBoard(null, null, null);
    assertInstanceOf(BoardReadResult.ParseError.class, result);
  }

  @Test
  void testParseInvalidJson() {
    BoardReadResult result =
        KiCadJsonReader.readBoard(new StringReader("{invalid JSON"), null, null);
    assertInstanceOf(BoardReadResult.ParseError.class, result);
  }

  @Test
  void testImportSession() throws Exception {
    String baseJson =
        "{\n"
            + "  \"designName\": \"TestBoard\",\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"index\": 0, \"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"index\": 1, \"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"outline\": {\n"
            + "    \"corners\": [\n"
            + "      {\"x\": 0.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 0.0},\n"
            + "      {\"x\": 100.0, \"y\": 80.0},\n"
            + "      {\"x\": 0.0, \"y\": 80.0}\n"
            + "    ],\n"
            + "    \"clearance\": 0.5\n"
            + "  },\n"
            + "  \"nets\": [\n"
            + "    {\"id\": 1, \"name\": \"VCC\"}\n"
            + "  ]\n"
            + "}";

    BoardReadResult baseResult = KiCadJsonReader.readBoard(new StringReader(baseJson), null, null);
    assertTrue(baseResult instanceof BoardReadResult.Success);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) baseResult).board();

    assertEquals(0, board.getTraces().size());
    assertEquals(0, board.getVias().size());

    String sessionJson =
        "{\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"traces\": [\n"
            + "    {\n"
            + "      \"id\": 1,\n"
            + "      \"netName\": \"VCC\",\n"
            + "      \"width\": 0.3,\n"
            + "      \"layerIndex\": 0,\n"
            + "      \"points\": [\n"
            + "        {\"x\": 5.0, \"y\": 10.0},\n"
            + "        {\"x\": 10.0, \"y\": 10.0}\n"
            + "      ]\n"
            + "    }\n"
            + "  ],\n"
            + "  \"vias\": [\n"
            + "    {\n"
            + "      \"id\": 1,\n"
            + "      \"netName\": \"VCC\",\n"
            + "      \"position\": {\"x\": 15.0, \"y\": 15.0},\n"
            + "      \"diameter\": 0.8,\n"
            + "      \"drill\": 0.4,\n"
            + "      \"startLayerIndex\": 0,\n"
            + "      \"endLayerIndex\": 1\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    KiCadJsonReader.importSession(new StringReader(sessionJson), board);

    assertEquals(1, board.getTraces().size());
    assertEquals(1, board.getVias().size());
  }

  @Test
  void testMissingOutlineFallback() {
    String json =
        "{\n"
            + "  \"unit\": \"MM\",\n"
            + "  \"resolution\": 1000.0,\n"
            + "  \"layers\": [\n"
            + "    {\"name\": \"F.Cu\", \"type\": \"signal\"},\n"
            + "    {\"name\": \"B.Cu\", \"type\": \"signal\"}\n"
            + "  ],\n"
            + "  \"nets\": [],\n"
            + "  \"netClasses\": [],\n"
            + "  \"components\": [\n"
            + "    {\n"
            + "      \"reference\": \"U1\",\n"
            + "      \"value\": \"CHIP\",\n"
            + "      \"footprint\": \"Generic\",\n"
            + "      \"position\": {\"x\": 10.0, \"y\": 20.0},\n"
            + "      \"rotation\": 0.0,\n"
            + "      \"layer\": \"F.Cu\",\n"
            + "      \"pads\": []\n"
            + "    },\n"
            + "    {\n"
            + "      \"reference\": \"U2\",\n"
            + "      \"value\": \"CHIP2\",\n"
            + "      \"footprint\": \"Generic\",\n"
            + "      \"position\": {\"x\": 30.0, \"y\": 40.0},\n"
            + "      \"rotation\": 0.0,\n"
            + "      \"layer\": \"F.Cu\",\n"
            + "      \"pads\": []\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    // Verify warning was populated
    assertFalse(success.warnings().isEmpty());
    assertTrue(success.warnings().get(0).contains("Board Outline/Boundary is missing"));

    // Check outline bounding box (10.0 to 30.0 x, 20.0 to 40.0 y; with 5mm padding -> x: 5 to 35,
    // y: 15 to 45)
    // Board space scales by 1000, and y is negated
    IntBox bounds = board.getOutline().boundingBox();
    // Padding of 5.0 mm = 5000 in board units
    // Min X: 10 * 1000 - 5000 = 5000
    // Max X: 30 * 1000 + 5000 = 35000
    // Min Y: 20 * 1000 - 5000 = 15000 (negated y coordinates will swap min/max in board space)
    // Max Y: 40 * 1000 + 5000 = 45000
    assertEquals(5000, bounds.ll.x);
    assertEquals(35000, bounds.ur.x);
    assertEquals(-45000, bounds.ll.y);
    assertEquals(-15000, bounds.ur.y);
  }

  @Test
  void testHostCadAndHostVersionParsed() {
    String json =
        """
        {
          "designName": "CustomHostBoard",
          "hostCad": "KiCadNightly",
          "hostVersion": "11.0.0-rc1",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 10.0, "y": 0.0},
              {"x": 10.0, "y": 10.0},
              {"x": 0.0, "y": 10.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertEquals("KiCadNightly", board.communication.specctraParserInfo.hostCad);
    assertEquals("11.0.0-rc1", board.communication.specctraParserInfo.hostVersion);
  }

  @Test
  void testBoardEdgeClearanceClassConfiguredFromOutline() {
    String json =
        """
        {
          "designName": "EdgeClearanceBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 50.0, "y": 0.0},
              {"x": 50.0, "y": 50.0},
              {"x": 0.0, "y": 50.0}
            ],
            "clearance": 0.5
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    var outline = board.getOutline();
    assertNotNull(outline);

    int edgeClassNo =
        board.rules.clearanceMatrix.getNo(KiCadJsonReader.BOARD_EDGE_CLEARANCE_CLASS_NAME);
    assertTrue(edgeClassNo > 1, "board_edge class should have index > 1");
    assertEquals(edgeClassNo, outline.clearanceClassIndex());

    // 0.5 mm * 1000.0 resolution = 500 board units
    assertEquals(500, board.rules.clearanceMatrix.getValue(edgeClassNo, 1, 0, false));
    assertEquals(500, board.rules.clearanceMatrix.getValue(1, edgeClassNo, 0, false));
  }

  @Test
  void testBoardEdgeClearanceDefaultWhenUnset() {
    String json =
        """
        {
          "designName": "DefaultEdgeBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 20.0, "y": 0.0},
              {"x": 20.0, "y": 20.0},
              {"x": 0.0, "y": 20.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    var outline = board.getOutline();
    assertNotNull(outline);

    assertEquals(1, outline.clearanceClassIndex(), "Outline should use default clearance class 1");
  }

  @Test
  void testNpthMountingHoleNonCopperLayers() {
    String json =
        """
        {
          "designName": "NpthTestBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "In1.Cu", "type": "signal"},
            {"index": 2, "name": "In2.Cu", "type": "signal"},
            {"index": 3, "name": "B.Cu", "type": "signal"}
          ],
          "netClasses": [
            {
              "name": "Default",
              "clearance": 0.25,
              "traceWidth": 0.25,
              "viaDiameter": 0.8,
              "viaDrill": 0.4,
              "netNames": ["Default"]
            }
          ],
          "nets": [],
          "components": [
            {
              "reference": "MTH1",
              "value": "MTH 6-32_NPTH",
              "footprint": "MountingHole:NPTH",
              "position": {"x": 20.0, "y": 20.0},
              "rotation": 0.0,
              "layer": "F.Cu",
              "pads": [
                {
                  "name": "",
                  "netName": "",
                  "shape": "circle",
                  "size": {"x": 3.81, "y": 3.81},
                  "offset": {"x": 0.0, "y": 0.0},
                  "position": {"x": 20.0, "y": 20.0},
                  "drill": 3.81,
                  "layers": ["F.Mask", "B.Mask"]
                }
              ]
            }
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 100.0, "y": 0.0},
              {"x": 100.0, "y": 100.0},
              {"x": 0.0, "y": 100.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    assertEquals(1, board.components.count());
    var pin = board.getPin(1, 0);
    assertNotNull(pin);
    assertEquals(4, pin.tileShapeCount(), "NPTH pin should span all 4 copper layers");
    assertEquals(0, pin.firstLayer());
    assertEquals(3, pin.lastLayer());
    assertEquals(
        1905.0,
        pin.getPadstack().getDrillRadius(),
        0.01,
        "Drill radius should match 3.81 mm drill diameter (1905 um)");
  }

  @Test
  void pasteOnlyPadIsNotCopper() {
    String json =
        """
        {
          "designName": "MaskOnlyTestBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "netClasses": [
            {
              "name": "Default",
              "clearance": 0.25,
              "traceWidth": 0.25,
              "viaDiameter": 0.8,
              "viaDrill": 0.4,
              "netNames": ["Default"]
            }
          ],
          "nets": [],
          "components": [
            {
              "reference": "LOGO1",
              "value": "Logo",
              "footprint": "Symbol:Logo",
              "position": {"x": 10.0, "y": 10.0},
              "rotation": 0.0,
              "layer": "F.Cu",
              "pads": [
                {
                  "name": "1",
                  "netName": "",
                  "shape": "circle",
                  "size": {"x": 1.0, "y": 1.0},
                  "offset": {"x": 0.0, "y": 0.0},
                  "position": {"x": 10.0, "y": 10.0},
                  "drill": 0.0,
                  "layers": ["F.Paste"]
                }
              ]
            }
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 50.0, "y": 0.0},
              {"x": 50.0, "y": 50.0},
              {"x": 0.0, "y": 50.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    assertEquals(1, board.components.count());
    assertTrue(board.getPins().isEmpty());
  }

  @Test
  void testNonCopperPadWithoutDrill() {
    String json =
        """
        {
          "designName": "MaskOnlyTestBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "netClasses": [
            {
              "name": "Default",
              "clearance": 0.25,
              "traceWidth": 0.25,
              "viaDiameter": 0.8,
              "viaDrill": 0.4,
              "netNames": ["Default"]
            }
          ],
          "nets": [],
          "components": [
            {
              "reference": "LOGO1",
              "value": "Logo",
              "footprint": "Symbol:Logo",
              "position": {"x": 10.0, "y": 10.0},
              "rotation": 0.0,
              "layer": "F.Cu",
              "pads": [
                {
                  "name": "1",
                  "netName": "",
                  "shape": "circle",
                  "size": {"x": 1.0, "y": 1.0},
                  "offset": {"x": 0.0, "y": 0.0},
                  "position": {"x": 10.0, "y": 10.0},
                  "drill": 0.0,
                  "layers": ["F.SilkS"]
                }
              ]
            }
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 50.0, "y": 0.0},
              {"x": 50.0, "y": 50.0},
              {"x": 0.0, "y": 50.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    assertEquals(1, board.components.count());
    var pin = board.getPin(1, 0);
    assertNotNull(pin);
    assertEquals(
        1, pin.tileShapeCount(), "Non-drilled pad on front layer should span exactly 1 layer");
    assertEquals(
        0, pin.firstLayer(), "Non-drilled pad on front component should be on layer 0 (F.Cu)");
    assertEquals(
        0, pin.lastLayer(), "Non-drilled pad on front component should be on layer 0 (F.Cu)");
  }

  @Test
  void testNonCopperPadOnBackComponent() {
    String json =
        """
        {
          "designName": "BackMaskTestBoard",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "In1.Cu", "type": "signal"},
            {"index": 2, "name": "In2.Cu", "type": "signal"},
            {"index": 3, "name": "B.Cu", "type": "signal"}
          ],
          "netClasses": [
            {
              "name": "Default",
              "clearance": 0.25,
              "traceWidth": 0.25,
              "viaDiameter": 0.8,
              "viaDrill": 0.4,
              "netNames": ["Default"]
            }
          ],
          "nets": [],
          "components": [
            {
              "reference": "LOGO_BOT",
              "value": "Logo",
              "footprint": "Symbol:Logo",
              "position": {"x": 10.0, "y": 10.0},
              "rotation": 0.0,
              "layer": "B.Cu",
              "pads": [
                {
                  "name": "1",
                  "netName": "",
                  "shape": "circle",
                  "size": {"x": 1.0, "y": 1.0},
                  "offset": {"x": 0.0, "y": 0.0},
                  "position": {"x": 10.0, "y": 10.0},
                  "drill": 0.0,
                  "layers": ["B.SilkS"]
                }
              ]
            }
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 50.0, "y": 0.0},
              {"x": 50.0, "y": 50.0},
              {"x": 0.0, "y": 50.0}
            ]
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    RoutingBoard board = (RoutingBoard) success.board();

    assertNotNull(board);
    assertEquals(1, board.components.count());
    var pin = board.getPin(1, 0);
    assertNotNull(pin);
    assertEquals(
        1, pin.tileShapeCount(), "Non-drilled pad on back layer should span exactly 1 layer");
    assertEquals(
        3, pin.firstLayer(), "Non-drilled pad on back component should be on layer 3 (B.Cu)");
    assertEquals(
        3, pin.lastLayer(), "Non-drilled pad on back component should be on layer 3 (B.Cu)");
  }

  @Test
  void lockedJsonComponentsStayFixedAndUnlockedOnesCanMove() {
    String json =
        """
        {
          "designName": "LockBoard",
          "unit": "MM",
          "resolution": 10000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "nets": [{"id": 1, "name": "N1", "className": "default"}],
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
              "reference": "J1",
              "value": "PAD",
              "footprint": "PAD",
              "position": {"x": 4.0, "y": 10.0},
              "rotation": 0.0,
              "layer": "F.Cu",
              "locked": true,
              "pads": [
                {
                  "name": "1",
                  "netName": "N1",
                  "shape": "circle",
                  "size": {"x": 0.8, "y": 0.8},
                  "offset": {"x": 0.0, "y": 0.0},
                  "layers": ["F.Cu"]
                }
              ]
            },
            {
              "reference": "C1",
              "value": "CAP",
              "footprint": "CAP",
              "position": {"x": 15.0, "y": 16.0},
              "rotation": 90.0,
              "layer": "B.Cu",
              "locked": false,
              "pads": [
                {
                  "name": "1",
                  "netName": "N1",
                  "shape": "circle",
                  "size": {"x": 0.8, "y": 0.8},
                  "offset": {"x": 0.0, "y": 0.0},
                  "layers": ["B.Cu"]
                }
              ]
            }
          ]
        }
        """;
    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    assertTrue(board.components.get("J1").positionFixed);
    assertFalse(board.components.get("C1").positionFixed);
    assertFalse(board.components.get("C1").placedOnFront());
    assertEquals(90.0, board.components.get("C1").getRotationInDegree(), 1.0e-9);

    String written = KiCadJsonWriter.write(board, "LockBoard");
    assertTrue(
        written.contains("\"reference\": \"C1\"") || written.contains("\"reference\":\"C1\""));
    KiCadBoardJson roundTrip =
        app.freerouting.util.gson.GsonProvider.GSON.fromJson(written, KiCadBoardJson.class);
    KiCadBoardJson.ComponentJson writtenC1 =
        roundTrip.components.stream()
            .filter(c -> "C1".equals(c.reference))
            .findFirst()
            .orElseThrow();
    assertEquals(15.0, writtenC1.position.x, 1.0e-6);
    assertEquals(16.0, writtenC1.position.y, 1.0e-6);
    assertEquals(90.0, writtenC1.rotation, 1.0e-9);
    assertEquals("B.Cu", writtenC1.layer);
  }

  @Test
  void writeKeepsMicrometrePlacementPrecision() {
    String json =
        """
        {
          "designName": "PrecisionBoard",
          "unit": "MM",
          "resolution": 10000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 50.0, "y": 0.0},
              {"x": 50.0, "y": 50.0},
              {"x": 0.0, "y": 50.0}
            ],
            "clearance": 0.5
          },
          "components": [
            {
              "reference": "FB4",
              "value": "Ferrite",
              "footprint": "R_0805",
              "position": {"x": 41.2875, "y": 24.6},
              "rotation": 0.0,
              "layer": "F.Cu",
              "locked": true,
              "pads": [
                {
                  "name": "1",
                  "netName": "VCC",
                  "shape": "rect",
                  "size": {"x": 1.0, "y": 1.2},
                  "offset": {"x": 0.0, "y": 0.0},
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
    String written = KiCadJsonWriter.write(board, "PrecisionBoard");
    KiCadBoardJson roundTrip =
        app.freerouting.util.gson.GsonProvider.KICAD_JSON.fromJson(written, KiCadBoardJson.class);
    KiCadBoardJson.ComponentJson writtenFb4 =
        roundTrip.components.stream()
            .filter(c -> "FB4".equals(c.reference))
            .findFirst()
            .orElseThrow();
    assertEquals(41.2875, writtenFb4.position.x, 1.0e-6);
    assertEquals(24.6, writtenFb4.position.y, 1.0e-6);
  }

  @Test
  void outlineHoleIsInsertedAsKeepout() {
    String json =
        """
        {
          "designName": "BoardWithCutoutHole",
          "unit": "MM",
          "resolution": 1000.0,
          "layers": [
            {"index": 0, "name": "F.Cu", "type": "signal"},
            {"index": 1, "name": "B.Cu", "type": "signal"}
          ],
          "outline": {
            "corners": [
              {"x": 0.0, "y": 0.0},
              {"x": 40.0, "y": 0.0},
              {"x": 40.0, "y": 20.0},
              {"x": 0.0, "y": 20.0}
            ],
            "holes": [
              [
                {"x": 15.0, "y": 8.0},
                {"x": 25.0, "y": 8.0},
                {"x": 25.0, "y": 12.0},
                {"x": 15.0, "y": 12.0}
              ]
            ],
            "clearance": 0.5
          }
        }
        """;

    BoardReadResult result = KiCadJsonReader.readBoard(new StringReader(json), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    long holeKeepouts =
        board.getItems().stream()
            .filter(ObstacleArea.class::isInstance)
            .filter(item -> item.isOnLayer(0))
            .count();
    assertEquals(1, holeKeepouts, "milled cutout hole must become a keepout");
    ObstacleArea hole =
        (ObstacleArea)
            board.getItems().stream()
                .filter(ObstacleArea.class::isInstance)
                .filter(item -> item.isOnLayer(0))
                .findFirst()
                .orElseThrow();
    assertFalse(hole.getArea().contains(new IntPoint(5000, -5000)));
    assertTrue(hole.getArea().contains(new IntPoint(20000, -10000)));
  }
}
