package app.freerouting.board.signalintegrity.scoring;

/**
 * Immutable result of comparing a candidate {@link CompositeScore} against a baseline.
 *
 * <p>When {@link #comparable()} is {@code false}, callers must fail closed and reject the
 * comparison rather than trusting {@link #delta()}.
 */
public record ComparisonResult(
    boolean comparable,
    double delta,
    boolean improved,
    boolean hotSpotRegressed,
    boolean truncated,
    String reason) {}
