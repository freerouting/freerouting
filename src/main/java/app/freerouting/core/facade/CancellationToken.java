package app.freerouting.core.facade;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Functional cooperative cancellation hook for headless routing execution.
 *
 * <p>Allows embedding runtimes (such as Web Workers, host CAD plugins, or external thread pools) to
 * signal two-stage cancellation to an active routing pipeline without thread interrupts:
 *
 * <ul>
 *   <li><b>Hard cancel</b> ({@link #isCancelled()} {@code == true} and {@link #isSoftCancelled()}
 *       {@code == false}): aborts immediately and skips final SES serialization.
 *   <li><b>Soft cancel</b> ({@link #isSoftCancelled()} {@code == true}): unwinds cleanly at the
 *       current pass/item boundary and still serializes the best routed checkpoint.
 * </ul>
 */
@FunctionalInterface
public interface CancellationToken {

  /** Returns {@code true} if cancellation (hard or soft) has been requested. */
  boolean isCancelled();

  /**
   * Returns {@code true} if a graceful soft-cancel has been requested (unwind cleanly and serialize
   * the best routed checkpoint). Hard cancellation takes precedence over soft cancellation.
   */
  default boolean isSoftCancelled() {
    return false;
  }

  /** Returns a cancellation token that is never cancelled. */
  static CancellationToken none() {
    return () -> false;
  }

  /**
   * Creates a mutable two-stage cancellation token supporting {@code softCancel()} and {@code
   * cancel()}.
   */
  static Controllable create() {
    return new Controllable();
  }

  /** Thread-safe mutable two-stage {@link CancellationToken}. */
  final class Controllable implements CancellationToken {
    private enum State {
      NONE,
      SOFT,
      HARD
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.NONE);

    /** Requests an immediate hard cancellation (no final SES serialization). */
    public void cancel() {
      this.state.set(State.HARD);
    }

    /**
     * Requests a graceful soft cancellation (unwind at the current pass/item boundary and serialize
     * the best routed checkpoint). Has no effect if hard cancellation was already requested.
     */
    public void softCancel() {
      this.state.compareAndSet(State.NONE, State.SOFT);
    }

    @Override
    public boolean isCancelled() {
      return this.state.get() != State.NONE;
    }

    @Override
    public boolean isSoftCancelled() {
      return this.state.get() == State.SOFT;
    }
  }
}
