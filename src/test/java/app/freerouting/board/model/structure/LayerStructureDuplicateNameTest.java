package app.freerouting.board.model.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.io.BoardReadResult;
import app.freerouting.logger.AllowErrorLogs;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.management.HeadlessBoardManager;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class LayerStructureDuplicateNameTest {

  @Test
  @AllowErrorLogs("Duplicate signal layer names are rejected with an error log")
  void duplicateSignalLayerNamesAreRejected() {
    String dsn = twoLayerDsn("Inner", "signal", "Inner", "signal");
    HeadlessBoardManager manager = new HeadlessBoardManager(null);
    BoardReadResult result =
        manager.loadFromSpecctraDsn(
            new java.io.ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.ParseError.class, result);
    assertTrue(((BoardReadResult.ParseError) result).detail().contains("Inner"));

    HeadlessRoutingSession.SessionSetupException thrown =
        assertThrows(
            HeadlessRoutingSession.SessionSetupException.class,
            () ->
                HeadlessRoutingSession.builder()
                    .designBytes(dsn.getBytes(StandardCharsets.UTF_8))
                    .designName("dup.dsn")
                    .prepare());
    assertTrue(thrown.getMessage().contains("Inner"));
  }

  @Test
  @AllowErrorLogs("A signal layer that shares a plane layer name is rejected with an error log")
  void signalLayerSharingPlaneLayerNameIsRejected() {
    String dsn = planeThenPromotedSignalDsn();
    HeadlessBoardManager manager = new HeadlessBoardManager(null);
    BoardReadResult result =
        manager.loadFromSpecctraDsn(
            new java.io.ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.ParseError.class, result);
    assertTrue(((BoardReadResult.ParseError) result).detail().contains("GND"));
  }

  @Test
  void duplicatePlaneLayerNamesOnlyWarn() {
    FRLogger.getLogEntries().clear();
    String dsn = duplicatePlaneDsn();
    HeadlessBoardManager manager = new HeadlessBoardManager(null);
    BoardReadResult result =
        manager.loadFromSpecctraDsn(
            new java.io.ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    assertFalse(board.layerStructure.layers[1].isSignal);
    assertFalse(board.layerStructure.layers[2].isSignal);
    String warning =
        "Plane layers 1 and 2 are both named 'GND'. They are not routed, but the shared name"
            + " can still confuse import. Rename them in the CAD program.";
    assertEquals(warning, board.layerStructure.duplicatePlaneLayerWarning());
    boolean logged = false;
    for (LogEntry entry : FRLogger.getLogEntries().getEntries(null, null)) {
      if (warning.equals(entry.getMessage())) {
        logged = true;
        break;
      }
    }
    assertTrue(logged, "the plane-name warning must be written to the log");
  }

  private static String duplicatePlaneDsn() {
    return """
    (pcb dup-plane.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer "F.Cu"
          (type signal)
        )
        (layer "GND"
          (type power)
          (use_net GND)
        )
        (layer "GND"
          (type power)
          (use_net GND)
        )
        (layer "B.Cu"
          (type signal)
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
      (network
        (net GND
          (pins)
        )
      )
    )
    """;
  }

  private static String planeThenPromotedSignalDsn() {
    return """
    (pcb dup-plane-signal.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer "F.Cu"
          (type signal)
        )
        (layer "GND"
          (type power)
        )
        (layer "GND"
          (type power)
        )
        (layer "B.Cu"
          (type signal)
        )
        (boundary
          (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
        )
        (plane GND
          (polygon GND 0  100 100  9900 100  9900 9900  100 9900  100 100)
        )
        (rule
          (width 200)
          (clearance 200)
        )
      )
      (placement)
      (library)
      (network
        (net GND
          (pins)
        )
      )
    )
    """;
  }

  private static String twoLayerDsn(
      String first, String firstType, String second, String secondType) {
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
