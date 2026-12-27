package app.freerouting.board.signalintegrity.operators;

/** Immutable execution outcome returned by a {@link SignalIntegrityOperator}. */
public record MoveOutcome(int tried, int accepted, boolean cancelled) {

  /** Empty no-op outcome. */
  public static final MoveOutcome NONE = new MoveOutcome(0, 0, false);
}
