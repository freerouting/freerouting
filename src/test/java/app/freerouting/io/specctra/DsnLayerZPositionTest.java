package app.freerouting.io.specctra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.parser.LayerStructure;
import app.freerouting.settings.GlobalSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** End-to-end tests for Specctra DSN per-layer Z position read, write, and round-trip. */
class DsnLayerZPositionTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  private static String createDsn(String layerDeclarations) {
    return """
        (pcb test_layer_z.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
        """
        + layerDeclarations
        + """
            (boundary
              (path pcb 0  0 0  20000 0  20000 20000  0 20000  0 0)
            )
            (rule (width 250) (clearance 200))
          )
          (placement
            (component PAD
              (place U1 2000 5000 front 0)
              (place U2 8000 5000 front 0)
            )
          )
          (library
            (image PAD
              (pin CirclePad 1 0 0)
            )
            (padstack CirclePad
              (shape (circle F.Cu 800))
              (attach off)
            )
          )
          (network
            (net N1 (pins U1-1 U2-1))
          )
        )
        """;
  }

  private RoutingBoard loadBoardFromString(String dsn) throws Exception {
    InputStream in = new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(in, null, null);
    assertInstanceOf(BoardReadResult.Success.class, result, "DSN read must succeed");
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  @Test
  void testTwoLayerDsnReadAndRoundTrip() throws Exception {
    String dsn =
        createDsn(
            """
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0175)))
            (layer B.Cu (type signal) (property (index 1) (z_mm 1.5825)))
            """);

    RoutingBoard board = loadBoardFromString(dsn);
    assertEquals(2, board.layerStructure.layers.length);
    assertEquals(0.0175, board.layerStructure.getLayerZMm(0), 1e-9);
    assertEquals(1.5825, board.layerStructure.getLayerZMm(1), 1e-9);
    assertEquals(1.565, board.layerStructure.viaLengthMm(0, 1), 1e-9);

    LayerStructure parserLayers = new LayerStructure(board.layerStructure);
    assertEquals(0.0175, parserLayers.layers[0].zMm, 1e-9);
    assertEquals(1.5825, parserLayers.layers[1].zMm, 1e-9);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DsnWriter.write(board, out, "test_two_layer_z", false);
    String exported = out.toString(StandardCharsets.UTF_8);

    assertTrue(exported.contains("(property (z_mm 0.0175))"));
    assertTrue(exported.contains("(property (z_mm 1.5825))"));

    RoutingBoard reloaded = loadBoardFromString(exported);
    assertEquals(0.0175, reloaded.layerStructure.getLayerZMm(0), 1e-9);
    assertEquals(1.5825, reloaded.layerStructure.getLayerZMm(1), 1e-9);
    assertEquals(1.565, reloaded.layerStructure.viaLengthMm(0, 1), 1e-9);
  }

  @Test
  void testFourLayerDsnWithPromotedPowerLayerAndAllViaSpans() throws Exception {
    String dsn =
        createDsn(
            """
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0175)))
            (layer In1.Cu (type power) (property (index 1) (z_mm 0.2175)))
            (layer In2.Cu (type signal) (property (index 2) (z_mm 1.3825)))
            (layer B.Cu (type signal) (property (index 3) (z_mm 1.5825)))
            """);

    RoutingBoard board = loadBoardFromString(dsn);
    assertEquals(4, board.layerStructure.layers.length);
    assertEquals(0.0175, board.layerStructure.getLayerZMm(0), 1e-9);
    assertEquals(0.2175, board.layerStructure.getLayerZMm(1), 1e-9);
    assertEquals(1.3825, board.layerStructure.getLayerZMm(2), 1e-9);
    assertEquals(1.5825, board.layerStructure.getLayerZMm(3), 1e-9);

    assertEquals(1.565, board.layerStructure.viaLengthMm(0, 3), 1e-9);
    assertEquals(0.200, board.layerStructure.viaLengthMm(0, 1), 1e-9);
    assertEquals(1.165, board.layerStructure.viaLengthMm(1, 2), 1e-9);
    assertEquals(0.200, board.layerStructure.viaLengthMm(2, 3), 1e-9);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DsnWriter.write(board, out, "test_four_layer_z", false);
    RoutingBoard reloaded = loadBoardFromString(out.toString(StandardCharsets.UTF_8));

    assertEquals(1.565, reloaded.layerStructure.viaLengthMm(0, 3), 1e-9);
    assertEquals(0.200, reloaded.layerStructure.viaLengthMm(0, 1), 1e-9);
    assertEquals(1.165, reloaded.layerStructure.viaLengthMm(1, 2), 1e-9);
    assertEquals(0.200, reloaded.layerStructure.viaLengthMm(2, 3), 1e-9);
  }

  @Test
  void testDsnWithoutZDataDefaultsToUnknownAndZeroViaLength() throws Exception {
    String dsn =
        createDsn(
            """
            (layer F.Cu (type signal) (property (index 0)))
            (layer B.Cu (type signal))
            """);

    RoutingBoard board = loadBoardFromString(dsn);
    assertNull(board.layerStructure.getLayerZMm(0));
    assertNull(board.layerStructure.getLayerZMm(1));
    assertEquals(0.0, board.layerStructure.viaLengthMm(0, 1), 1e-9);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DsnWriter.write(board, out, "test_no_z", false);
    String exported = out.toString(StandardCharsets.UTF_8);
    assertFalse(exported.contains("z_mm"), "Exported DSN should not emit z_mm when unknown");
  }

  @Test
  void testInvalidZPropertyIsIgnoredGracefully() throws Exception {
    String dsn =
        createDsn(
            """
            (layer F.Cu (type signal) (property (z_mm not_a_number)))
            (layer B.Cu (type signal) (property (z_mm 0)))
            """);

    RoutingBoard board = loadBoardFromString(dsn);
    assertNotNull(board);
    assertNull(board.layerStructure.getLayerZMm(0));
    assertEquals(0.0, board.layerStructure.getLayerZMm(1), 1e-9);
    assertEquals(0.0, board.layerStructure.viaLengthMm(0, 1), 1e-9);
  }
}
