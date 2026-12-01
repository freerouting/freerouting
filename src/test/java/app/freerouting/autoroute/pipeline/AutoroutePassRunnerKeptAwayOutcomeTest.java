package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RouterCounters;
import app.freerouting.core.StoppableThread;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AutoroutePassRunnerKeptAwayOutcomeTest {

  private static final String DSN =
      """
      (pcb outcome (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 7000 6000)) (rule (width 150) (clearance 150)))
        (placement
          (component CA (place A 5000 5000 front 0)) (component CB (place B 5095 4751 front 0)))
        (library
          (image CA (pin PA 1 0 0)) (image CB (pin PB 1 0 0))
          (padstack PA (shape (rect top -200 -300 200 300)) (attach off))
          (padstack PB (shape (rect bottom -300 -200 300 200)) (attach off)))
        (network (net N1 (pins A-1)) (net N2 (pins B-1))))
      """;

  private static RoutingBoard loadBoard() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8)), null, null, "test");
    assertInstanceOf(BoardReadResult.Success.class, result);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static class IdleThread extends StoppableThread {
    @Override
    protected void threadAction() {}
  }

  @Test
  void relationOnlyResolvesWhenNetHasNoRemainingIncompletes() {
    RoutingBoard board = loadBoard();
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    BatchAutorouter router =
        new BatchAutorouter(
            new IdleThread(), board, settings, true, true, settings.getStartRipupCosts(), 500);

    int net1 = 1;
    int net2 = 2;

    // Net 1 ripped net 2 twice -> net 2 is kept away from net 1
    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 1);
    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 2);
    assertTrue(router.ripupMemory.isKeptAway(net2));
    assertEquals(Set.of(net1), router.ripupMemory.netsNotToRip(net2));

    AutoroutePassRunner runner = new AutoroutePassRunner(router);
    RouterCounters counters = new RouterCounters();

    // Pass 3: Net 2 was attempted, but incompleteNets still contains net 2 (e.g. multi-pin net had
    // a connection fail)
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(net2), counters, 3);

    // Net 2 is STILL kept away from net 1 because it did not fully complete
    assertTrue(router.ripupMemory.isKeptAway(net2));
    assertEquals(Set.of(net1), router.ripupMemory.netsNotToRip(net2));

    // Pass 4: Net 2 was attempted, and no incompletes remain for net 2
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(), counters, 4);

    // Now net 2 is resolved and no longer kept away
    assertFalse(router.ripupMemory.isKeptAway(net2));
    assertEquals(0, router.ripupMemory.activeCount());
  }

  @Test
  void retiringCyclicConflictRecordsMaxRipupDepthReachedInFailureLog() {
    RoutingBoard board = loadBoard();
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    BatchAutorouter router =
        new BatchAutorouter(
            new IdleThread(), board, settings, true, true, settings.getStartRipupCosts(), 500);

    int net1 = 1;
    int net2 = 2;
    final String net1Name = board.rules.nets.get(net1).name;
    final String net2Name = board.rules.nets.get(net2).name;

    // Net 1 rips net 2 twice -> net 2 is kept away from net 1
    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 1);
    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 2);

    AutoroutePassRunner runner = new AutoroutePassRunner(router);
    RouterCounters counters = new RouterCounters();

    // Net 2 fails twice while kept away from net 1 -> relation flips (net 1 kept away from net 2)
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(net2), counters, 3);
    assertNull(board.failureLog.getNetFailureReasons().get(net2Name));
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(net2), counters, 4);
    assertTrue(router.ripupMemory.isKeptAway(net1));
    assertNull(board.failureLog.getNetFailureReasons().get(net1Name));
    assertNull(board.failureLog.getNetFailureReasons().get(net2Name));

    // Net 1 fails twice while kept away from net 2 (net 2 is now routed) -> pair retires
    runner.resolveKeptAwayOutcomes(Set.of(net1), Set.of(net1), counters, 5);
    assertNull(board.failureLog.getNetFailureReasons().get(net1Name));
    runner.resolveKeptAwayOutcomes(Set.of(net1), Set.of(net1), counters, 6);

    assertTrue(router.ripupMemory.isRetired(net1, net2));
    FailureReason reason = board.failureLog.getNetFailureReasons().get(net1Name);
    assertNotNull(reason);
    assertEquals(FailureReason.FailureType.MAX_RIPUP_DEPTH_REACHED, reason.type());
    assertTrue(reason.description().contains(net2Name));
    assertNull(
        board.failureLog.getNetFailureReasons().get(net2Name),
        "Partner net that completed routing should not receive a failure reason");
  }

  @Test
  void retiringCyclicConflictRecordsMaxRipupDepthReachedForBothIncompleteNets() {
    RoutingBoard board = loadBoard();
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    BatchAutorouter router =
        new BatchAutorouter(
            new IdleThread(), board, settings, true, true, settings.getStartRipupCosts(), 500);

    int net1 = 1;
    int net2 = 2;
    final String net1Name = board.rules.nets.get(net1).name;
    final String net2Name = board.rules.nets.get(net2).name;

    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 1);
    router.ripupMemory.recordRipupOfNets(net1, List.of(net2), 2);

    AutoroutePassRunner runner = new AutoroutePassRunner(router);
    RouterCounters counters = new RouterCounters();

    // Flip relation
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(net2), counters, 3);
    runner.resolveKeptAwayOutcomes(Set.of(net2), Set.of(net2), counters, 4);

    // Retire relation with both nets still incomplete
    runner.resolveKeptAwayOutcomes(Set.of(net1), Set.of(net1, net2), counters, 5);
    runner.resolveKeptAwayOutcomes(Set.of(net1), Set.of(net1, net2), counters, 6);

    assertTrue(router.ripupMemory.isRetired(net1, net2));
    FailureReason reason1 = board.failureLog.getNetFailureReasons().get(net1Name);
    FailureReason reason2 = board.failureLog.getNetFailureReasons().get(net2Name);
    assertNotNull(reason1);
    assertNotNull(reason2);
    assertEquals(FailureReason.FailureType.MAX_RIPUP_DEPTH_REACHED, reason1.type());
    assertEquals(FailureReason.FailureType.MAX_RIPUP_DEPTH_REACHED, reason2.type());
    assertTrue(reason1.description().contains(net2Name));
    assertTrue(reason2.description().contains(net1Name));
  }
}
