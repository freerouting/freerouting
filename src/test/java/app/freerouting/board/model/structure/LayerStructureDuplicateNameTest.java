package app.freerouting.board.model.structure;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class LayerStructureDuplicateNameTest {

  @Test
  void duplicateSignalLayerNamesStopTheSession() throws Exception {
    String dsn = twoLayerDsn("GND plane", "signal", "GND plane", "signal");
    BoardReadResult read =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null, "dup.dsn");
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) read).board();
    String error = board.layerStructure.duplicateSignalLayerError();
    assertNotNull(error);
    assertTrue(error.contains("GND plane"));
    assertTrue(error.contains("Rename them in the CAD program"));

    try {
      HeadlessRoutingSession.builder()
          .designBytes(dsn.getBytes(StandardCharsets.UTF_8))
          .designName("dup.dsn")
          .prepare();
      throw new AssertionError("duplicate signal layer names must stop the session");
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      assertTrue(e.getMessage().contains("GND plane"));
    }
  }

  @Test
  void duplicatePlaneLayerNamesOnlyWarn() {
    LayerStructure layers =
        new LayerStructure(new Layer[] {new Layer("GND", false), new Layer("GND", false)});
    assertNull(layers.duplicateSignalLayerError());
    assertNotNull(layers.duplicatePlaneLayerWarning());
    assertTrue(layers.duplicatePlaneLayerWarning().contains("GND"));
  }

  private static String twoLayerDsn(String first, String firstType, String second, String secondType) {
    return """
        (pcb dup.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer "%s"
              (type %s)
            )
            (layer "%s"
              (type %s)
            )
            (boundary
              (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
            )
            (rule
              (width 200)
              (clearance 200)
            )
          )
          (placement)
          (library)
          (network)
        )
        """
        .formatted(first, firstType, second, secondType);
  }
}
