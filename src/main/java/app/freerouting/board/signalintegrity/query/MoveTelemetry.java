package app.freerouting.board.signalintegrity.query;

/**
 * Lightweight, non-allocating candidate move outcome counter for Tier 0 transaction telemetry.
 *
 * <p>Intended for thread-confined single-stage execution.
 */
public final class MoveTelemetry {

  private int accepted;
  private int rejectedClearance;
  private int rejectedLength;
  private int rejectedAngle;
  private int rejectedEnergy;
  private int rolledBack;

  /** Resets all counters to zero for reuse. */
  public void reset() {
    this.accepted = 0;
    this.rejectedClearance = 0;
    this.rejectedLength = 0;
    this.rejectedAngle = 0;
    this.rejectedEnergy = 0;
    this.rolledBack = 0;
  }

  public void recordAccepted() {
    this.accepted++;
  }

  public void recordRejectedClearance() {
    this.rejectedClearance++;
  }

  public void recordRejectedLength() {
    this.rejectedLength++;
  }

  public void recordRejectedAngle() {
    this.rejectedAngle++;
  }

  public void recordRejectedEnergy() {
    this.rejectedEnergy++;
  }

  public void recordRolledBack() {
    this.rolledBack++;
  }

  public int accepted() {
    return this.accepted;
  }

  public int rejectedClearance() {
    return this.rejectedClearance;
  }

  public int rejectedLength() {
    return this.rejectedLength;
  }

  public int rejectedAngle() {
    return this.rejectedAngle;
  }

  public int rejectedEnergy() {
    return this.rejectedEnergy;
  }

  public int rolledBack() {
    return this.rolledBack;
  }
}
