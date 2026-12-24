package app.freerouting.datastructures;

/**
 * Stops a search after a fixed number of steps. Each call of {@link #limitExceeded()} counts as one
 * step.
 *
 * <p>Unlike a {@link TimeLimit}, the step at which the search stops does not depend on the speed or
 * the load of the machine, so the same board and settings always give the same result. An instance
 * is used by one thread at a time.
 */
public final class WorkLimit implements SearchLimit {

  private final long maxSteps;
  private long steps;

  /** Creates a limit that is exceeded after maxSteps steps. */
  public WorkLimit(long maxSteps) {
    if (maxSteps < 0) {
      throw new IllegalArgumentException("maxSteps must not be negative: " + maxSteps);
    }
    this.maxSteps = maxSteps;
  }

  /** Counts one step. Returns true, if more than maxSteps steps were asked for. */
  @Override
  public boolean limitExceeded() {
    if (this.steps < this.maxSteps) {
      this.steps++;
      return false;
    }
    return true;
  }

  /** Returns the number of steps counted so far. */
  public long steps() {
    return this.steps;
  }
}
