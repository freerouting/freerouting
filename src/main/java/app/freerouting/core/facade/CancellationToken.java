package app.freerouting.core.facade;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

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

  /** Returns {@code true} if execution is currently paused. */
  default boolean isPaused() {
    return false;
  }

  /** Blocks cooperatively while paused until resumed or cancelled. */
  default void awaitIfPaused() {}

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

  /** Thread-safe mutable two-stage {@link CancellationToken} with cooperative pause/resume. */
  final class Controllable implements CancellationToken {
    private enum State {
      NONE,
      SOFT,
      HARD
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.NONE);
    private final ReentrantLock pauseLock = new ReentrantLock();
    private final Condition unpausedOrCancelled = pauseLock.newCondition();
    private volatile boolean paused;

    /** Requests an immediate hard cancellation (no final SES serialization). */
    public void cancel() {
      pauseLock.lock();
      try {
        this.state.set(State.HARD);
        this.paused = false;
        this.unpausedOrCancelled.signalAll();
      } finally {
        pauseLock.unlock();
      }
    }

    /**
     * Requests a graceful soft cancellation (unwind at the current pass/item boundary and serialize
     * the best routed checkpoint). Has no effect if hard cancellation was already requested.
     */
    public void softCancel() {
      pauseLock.lock();
      try {
        this.state.compareAndSet(State.NONE, State.SOFT);
        this.paused = false;
        this.unpausedOrCancelled.signalAll();
      } finally {
        pauseLock.unlock();
      }
    }

    /**
     * Pauses execution cooperatively until {@link #resume()} or cancellation is requested.
     *
     * @return {@code true} if transitioned from running to paused, {@code false} if already paused
     *     or cancelled
     */
    public boolean pause() {
      pauseLock.lock();
      try {
        if (this.state.get() != State.NONE || this.paused) {
          return false;
        }
        this.paused = true;
        return true;
      } finally {
        pauseLock.unlock();
      }
    }

    /**
     * Resumes a paused execution.
     *
     * @return {@code true} if transitioned from paused to running, {@code false} if not paused
     */
    public boolean resume() {
      pauseLock.lock();
      try {
        if (!this.paused) {
          return false;
        }
        this.paused = false;
        this.unpausedOrCancelled.signalAll();
        return true;
      } finally {
        pauseLock.unlock();
      }
    }

    @Override
    public boolean isCancelled() {
      return this.state.get() != State.NONE;
    }

    @Override
    public boolean isSoftCancelled() {
      return this.state.get() == State.SOFT;
    }

    @Override
    public boolean isPaused() {
      return this.paused && this.state.get() == State.NONE;
    }

    @Override
    public void awaitIfPaused() {
      if (!this.paused || isCancelled()) {
        return;
      }
      pauseLock.lock();
      try {
        while (this.paused && this.state.get() == State.NONE) {
          this.unpausedOrCancelled.await();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        pauseLock.unlock();
      }
    }
  }
}
