package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Trace;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The optimizer necks only the nets that carry necked traces already. It rips the item it optimizes
 * before it reroutes, so a net whose only necked traces are the ripped ones must still count as
 * necked, or the optimizer can never reroute that connection at the neck width.
 */
class BatchOptimizerNeckedConnectionTest {

  /**
   * A wall splits the board, with a 0.6 mm slot that a 0.15 mm trace passes (0.15 + 2 x 0.2 mm
   * clearance) and the 0.4 mm class width does not. Net NECK goes through the slot with a 68 mm
   * detour at 0.15 mm, its only trace; the straight route through the slot is 30 mm.
   */
  private static final String DSN =
      """
      (pcb necked (resolution um 10) (unit um)
        (structure (layer top (type signal))
          (boundary (rect pcb 0 0 40000 25000))
          (keepout (rect signal 19800 0 20200 12200))
          (keepout (rect signal 19800 12800 20200 25000))
          (via V) (rule (width 400) (clearance 200)))
        (placement (component C (place D1 5000 12500 front 0) (place D2 35000 12500 front 0)))
        (library (image C (pin P 1 0 0))
          (padstack P (shape (circle top 800)) (attach off))
          (padstack V (shape (circle top 600)) (attach off)))
        (network (net NECK (pins D1-1 D2-1)))
        (wiring
          (wire (path top 150 5000 12500 5000 22000 15000 22000 15000 12500 25000 12500
            25000 3000 35000 3000 35000 12500) (net NECK))))
      """;

  @Test
  void optimizerReroutesAConnectionWhoseOnlyNeckedTraceItRipped() {
    RoutingJob job = jobFor(loadBoard());
    BoardStatistics before = job.board.getStatistics();
    assertEquals(0, before.connections.incompleteCount);
    assertEquals(68.0f, before.traces.totalLengthMm, 0.01f);

    new BatchOptimizer(job).runBatchLoop();

    BoardStatistics after = job.board.getStatistics();
    assertEquals(0, after.connections.incompleteCount);
    assertEquals(0, after.clearanceViolations.totalCount);
    assertTrue(
        after.traces.totalLengthMm < 40.0f,
        "the detour must be rerouted through the slot at the neck width, length "
            + after.traces.totalLengthMm
            + " mm");
    for (Trace trace : job.board.getTraces()) {
      assertTrue(
          trace.getHalfWidth()
              < job.board.rules.getTraceHalfWidth(trace.getNetNumber(0), trace.getLayer()),
          "the reroute runs at the neck width");
    }
  }

  private static RoutingBoard loadBoard() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8)), null, null, "necked");
    assertInstanceOf(BoardReadResult.Success.class, result);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static RoutingJob jobFor(RoutingBoard board) {
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.neckWidthUm = 150.0;
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.optimizer.enabled = true;
    settings.optimizer.maxThreads = 1;

    RoutingJob job = new RoutingJob();
    job.board = board;
    job.routerSettings = settings;
    job.thread =
        new StoppableThread() {
          @Override
          protected void threadAction() {}
        };
    return job;
  }
}
