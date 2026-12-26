package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.trace.PolylineTrace;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Removes strictly dead dangling {@link PolylineTrace} stubs without increasing {@code
 * routingLedger().incompleteCount()}.
 *
 * <p>Skips {@code SHOVE_FIXED} / {@code USER_FIXED} traces unconditionally and rolls back any
 * removal that increases incomplete connections.
 */
public final class DeadStubTrimmingOperator implements SignalIntegrityOperator {

  private final int maxRemovalsPerPass;

  /** Creates a dead-stub trimming operator capped at {@code maxRemovalsPerPass}. */
  public DeadStubTrimmingOperator(int maxRemovalsPerPass) {
    this.maxRemovalsPerPass = Math.max(1, maxRemovalsPerPass);
  }

  @Override
  public MoveOutcome apply(OperatorContext context) {
    if (context == null || context.isCancelled()) {
      return new MoveOutcome(0, 0, context != null && context.isCancelled());
    }
    RoutingBoard board = context.board();
    BoardDeltaJournal journal = context.journal();
    MoveTelemetry telemetry = context.telemetry();

    Set<Integer> lockedNets =
        OperatorSupport.collectLockedNets(context.structuralContext(), context.policy());
    List<PolylineTrace> candidates = new ArrayList<>();
    for (Trace t : board.getTraces()) {
      if (t instanceof PolylineTrace pt
          && !pt.isShoveFixed()
          && !pt.isUserFixed()
          && !pt.isDeletionForbidden()
          && !OperatorSupport.hasLockedNet(pt, lockedNets)) {
        candidates.add(pt);
      }
    }
    candidates.sort(Comparator.comparingInt(Item::getId));

    int tried = 0;
    int accepted = 0;
    boolean cancelled = false;
    int baselineIncomplete = board.routingLedger().incompleteCount();

    for (PolylineTrace trace : candidates) {
      if (accepted >= this.maxRemovalsPerPass) {
        break;
      }
      if (context.isCancelled()) {
        cancelled = true;
        break;
      }
      if (board.getItem(trace.getId()) == null) {
        continue;
      }
      Collection<Item> startContacts = trace.getNormalContacts(trace.firstCorner(), true);
      Collection<Item> endContacts = trace.getNormalContacts(trace.lastCorner(), true);
      boolean startOpen = startContacts.isEmpty();
      boolean endOpen = endContacts.isEmpty();
      if (!startOpen && !endOpen) {
        continue;
      }
      // Do not strand a connected Via by deleting its sole attached stub trace.
      if (containsVia(startContacts) || containsVia(endContacts)) {
        continue;
      }

      tried++;
      boolean removed = false;
      boolean kept = false;
      try {
        if (!board.removeItems(List.of((Item) trace))) {
          if (telemetry != null) {
            telemetry.recordRejectedClearance();
          }
          continue;
        }
        removed = true;
        if (board.routingLedger().incompleteCount() > baselineIncomplete) {
          if (telemetry != null) {
            telemetry.recordRejectedClearance();
          }
          continue;
        }
        journal.recordRemoval(trace);
        kept = true;
        accepted++;
        if (telemetry != null) {
          telemetry.recordAccepted();
        }
      } finally {
        if (!kept && removed) {
          board.insertItem(trace);
        }
      }
    }
    return new MoveOutcome(tried, accepted, cancelled);
  }

  private static boolean containsVia(Collection<Item> items) {
    for (Item item : items) {
      if (item instanceof Via) {
        return true;
      }
    }
    return false;
  }
}
