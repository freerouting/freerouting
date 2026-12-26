package app.freerouting.board.signalintegrity.operators;

/** Minimal contract for a deterministic, thread-confined Tier 4 copper movement operator. */
@FunctionalInterface
public interface SignalIntegrityOperator {

  /** Executes a single bounded pass of this operator against {@code context}. */
  MoveOutcome apply(OperatorContext context);
}
