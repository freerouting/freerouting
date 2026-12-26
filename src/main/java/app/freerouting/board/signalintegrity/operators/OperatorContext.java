package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.scoring.LengthBudgetSnapshot;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.datastructures.Stoppable;
import java.util.Objects;

/**
 * Thread-confined execution context passed to Tier 4 {@link SignalIntegrityOperator}s.
 *
 * <p>Holds {@link ObjectiveWeights} (not a {@code CompositeObjective} instance, since {@code
 * CompositeObjective} is purely static) and must never be shared across concurrent worker threads.
 */
public record OperatorContext(
    RoutingBoard board,
    StructuralContext structuralContext,
    ParasiticSummary parasiticSummary,
    ObjectiveWeights weights,
    RulePolicy policy,
    LengthBudgetSnapshot lengthSnapshot,
    BoardDeltaJournal journal,
    MoveTelemetry telemetry,
    Stoppable stoppable,
    AngleRestriction angleRestriction) {

  /** Compact constructor validating required board and journal contracts. */
  public OperatorContext {
    Objects.requireNonNull(board, "board must not be null");
    Objects.requireNonNull(journal, "journal must not be null");
    weights = weights != null ? weights : ObjectiveWeights.defaults();
    policy = policy != null ? policy : RulePolicy.defaults();
    angleRestriction = angleRestriction != null ? angleRestriction : AngleRestriction.NONE;
  }

  /** Returns {@code true} if execution has been cancelled or the current thread interrupted. */
  public boolean isCancelled() {
    return Thread.currentThread().isInterrupted()
        || (stoppable != null && stoppable.isStopRequested());
  }
}
