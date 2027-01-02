package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.events.BoardSnapshotEvent;
import app.freerouting.autoroute.events.BoardSnapshotEventListener;
import app.freerouting.autoroute.events.BoardUpdatedEvent;
import app.freerouting.autoroute.events.BoardUpdatedEventListener;
import app.freerouting.autoroute.events.TaskStateChangedEvent;
import app.freerouting.autoroute.events.TaskStateChangedEventListener;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RouterCounters;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.settings.RouterSettings;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Interface for named algorithms, e.g. "Freerouting Classic Fast Autorouter v1.0" for Autorouter,
 * "Freerouting Classic Optimizer v1.0" for route optimization.
 */
public abstract sealed class NamedAlgorithm implements Serializable
    permits BatchAutorouter, BatchOptimizer {

  protected final transient StoppableThread thread;
  protected final transient List<BoardSnapshotEventListener> boardSnapshotEventListeners =
      new ArrayList<>();
  protected final transient List<BoardUpdatedEventListener> boardUpdatedEventListeners =
      new ArrayList<>();
  protected final transient List<TaskStateChangedEventListener> taskStateChangedEventListeners =
      new ArrayList<>();
  protected final RouterSettings settings;
  // The routing board.
  // NOTE: Declared transient so that both Java object serialisation and Gson skip it.
  // RoutingBoard is not JSON-serialisable, so it must be excluded from any serialised
  // representation of a NamedAlgorithm. Callers are responsible for re-injecting the
  // board reference after deserialisation if needed.
  protected transient RoutingBoard board;

  /** Points this algorithm at the board the job is using now. */
  public void useBoard(RoutingBoard board) {
    this.board = board;
  }

  /** NamedAlgorithm. */
  protected NamedAlgorithm(StoppableThread thread, RoutingBoard board, RouterSettings settings) {
    this.thread = thread;
    this.board = board;
    this.settings = settings;
  }

  /**
   * Returns the id of the algorithm.
   *
   * @return The id of the algorithm.
   */
  protected abstract String getId();

  /**
   * Returns the name of the algorithm.
   *
   * @return The name of the algorithm.
   */
  protected abstract String getName();

  /**
   * Returns the version of the algorithm.
   *
   * @return The version of the algorithm.
   */
  protected abstract String getVersion();

  /**
   * Returns the description of the algorithm.
   *
   * @return The description of the algorithm.
   */
  protected abstract String getDescription();

  /**
   * Returns the type of the algorithm.
   *
   * @return The type of the algorithm.
   */
  protected abstract NamedAlgorithmType getType();

  /** Adds a listener for board snapshot events. */
  public void addBoardSnapshotEventListener(BoardSnapshotEventListener listener) {
    boardSnapshotEventListeners.add(listener);
  }

  /** Fires a board snapshot event. */
  public void fireBoardSnapshotEvent(RoutingBoard board) {
    BoardSnapshotEvent event = new BoardSnapshotEvent(this, board);
    for (BoardSnapshotEventListener listener : boardSnapshotEventListeners) {
      listener.onBoardSnapshotEvent(event);
    }
  }

  /**
   * Copies listeners onto another algorithm stage so a fallback attempt reports the same events.
   */
  public void copyListenersFrom(NamedAlgorithm source) {
    this.boardSnapshotEventListeners.addAll(source.boardSnapshotEventListeners);
    this.boardUpdatedEventListeners.addAll(source.boardUpdatedEventListeners);
    this.taskStateChangedEventListeners.addAll(source.taskStateChangedEventListeners);
  }

  /** Adds a listener for board updated events. */
  public void addBoardUpdatedEventListener(BoardUpdatedEventListener listener) {
    boardUpdatedEventListeners.add(listener);
  }

  /**
   * Returns true when someone listens to board updated events. The statistics these events carry
   * cost a scan of the whole board, so callers skip them when nobody would read them.
   */
  public boolean hasBoardUpdatedEventListeners() {
    return !boardUpdatedEventListeners.isEmpty();
  }

  /**
   * Returns true when a listener reads the board statistics of board updated events. Building them
   * scans the whole board: listeners that only need to know the board changed do not count.
   */
  public boolean hasBoardStatisticsReaders() {
    for (BoardUpdatedEventListener listener : boardUpdatedEventListeners) {
      if (listener.readsBoardStatistics()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Fires a board updated event. This happens when the board has been updated, e.g. after a route
   * has been added.
   */
  public void fireBoardUpdatedEvent(
      BoardStatistics boardStatistics, RouterCounters routerCounters, RoutingBoard board) {
    BoardUpdatedEvent event = new BoardUpdatedEvent(this, boardStatistics, routerCounters, board);
    for (BoardUpdatedEventListener listener : boardUpdatedEventListeners) {
      listener.onBoardUpdatedEvent(event);
    }
  }

  /** Adds a listener for task state changed events. */
  public void addTaskStateChangedEventListener(TaskStateChangedEventListener listener) {
    taskStateChangedEventListeners.add(listener);
  }

  /**
   * Fires a task state changed event. This happens when the state of the task changes, e.g. from
   * running to stopped, or we start a new pass of the current process.
   */
  public void fireTaskStateChangedEvent(TaskStateChangedEvent event) {
    for (TaskStateChangedEventListener listener : taskStateChangedEventListeners) {
      listener.onTaskStateChangedEvent(event);
    }
  }
}
