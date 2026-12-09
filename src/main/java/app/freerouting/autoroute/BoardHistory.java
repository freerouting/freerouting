package app.freerouting.autoroute;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.ClearanceBaseline;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.RoutingCostSettings;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Records, manages and ranks the boards that were generated during the routing process. This
 * implementation is thread-safe.
 *
 * <p>The history is bounded to {@link #MAX_HISTORY_SIZE} entries. When the cap is reached, the
 * lowest-scoring entry is evicted before adding the new one. This prevents unbounded memory growth
 * during long routing sessions (see Issue #684).
 */
public class BoardHistory {

  /**
   * Maximum number of board snapshots retained in memory at any time. Each snapshot stores the
   * fully serialised board as a {@code byte[]}, which can be several megabytes for complex designs.
   * Keeping the cap low is critical for long routing sessions.
   */
  public static final int MAX_HISTORY_SIZE = 30;

  private final int maxHistorySize;
  private final List<BoardHistoryEntry> boards = Collections.synchronizedList(new ArrayList<>());
  private final RouterSettings routerSettings;
  private final ReadWriteLock rwLock = new ReentrantReadWriteLock();

  /** Constructs a BoardHistory with default maximum history size. */
  public BoardHistory(RouterSettings routerSettings) {
    this(routerSettings, MAX_HISTORY_SIZE);
  }

  /** Package-private constructor that allows a custom cap. Intended for unit tests only. */
  BoardHistory(RouterSettings routerSettings, int maxHistorySize) {
    this.routerSettings = routerSettings;
    this.maxHistorySize = maxHistorySize;
  }

  /** Compatibility constructor for tests and callers that explicitly select legacy scoring. */
  @Deprecated
  public BoardHistory(RoutingCostSettings scoringSettings) {
    this(createLegacyRouterSettings(scoringSettings), MAX_HISTORY_SIZE);
  }

  /** Compatibility constructor for tests and callers that explicitly select legacy scoring. */
  @Deprecated
  BoardHistory(RoutingCostSettings scoringSettings, int maxHistorySize) {
    this(createLegacyRouterSettings(scoringSettings), maxHistorySize);
  }

  /** Adds a routing board to history if it improves overall score or space permits. */
  public synchronized void add(RoutingBoard board) {
    if (contains(board)) {
      return;
    }

    if (boards.size() >= maxHistorySize) {
      // Compute the new board's score before the expensive serialisation so we can
      // skip adding boards that would not improve the history.
      float newScore = new BoardStatistics(board).getRouterScore(routerSettings);

      // Find the worst-scoring entry via a linear scan (O(n), n ≤ MAX_HISTORY_SIZE).
      // Thread safety: this method is `synchronized`, so no other thread can modify
      // `boards` through any other synchronized method while we iterate here.
      int worstIndex = 0;
      float worstScore = boards.get(0).score;
      for (int i = 1; i < boards.size(); i++) {
        if (boards.get(i).score < worstScore) {
          worstScore = boards.get(i).score;
          worstIndex = i;
        }
      }

      // Only evict the worst entry if the new board scores strictly better.
      // If the new board is equal or worse than the current worst, skip serialisation
      // entirely — adding it would not improve the retained set.
      if (newScore <= worstScore) {
        return;
      }
      boards.remove(worstIndex);
    }

    boards.add(new BoardHistoryEntry(board, routerSettings));
  }

  private static RouterSettings createLegacyRouterSettings(RoutingCostSettings scoringSettings) {
    RouterSettings settings = new RouterSettings();
    settings.scoring = scoringSettings;
    return settings;
  }

  /** Clears all boards from history. */
  public synchronized void clear() {
    boards.clear();
  }

  /** Returns true if the board snapshot is already present in history. */
  public boolean contains(RoutingBoard board) {
    String hash = board.getHash();
    rwLock.readLock().lock();
    try {
      for (BoardHistoryEntry entry : boards) {
        if (entry.hash.equals(hash)) {
          return true;
        }
      }
      return false;
    } finally {
      rwLock.readLock().unlock();
    }
  }

  /** Removes the specified board snapshot from history. */
  public synchronized void remove(RoutingBoard board) {
    String hash = board.getHash();
    for (int i = 0; i < boards.size(); i++) {
      if (boards.get(i).hash.equals(hash)) {
        boards.remove(i);
        return;
      }
    }
  }

  /** Returns the highest score among all boards currently in history. */
  public float getMaxScore() {
    rwLock.readLock().lock();
    try {
      float maxScore = 0;
      for (BoardHistoryEntry entry : boards) {
        if (entry.score > maxScore) {
          maxScore = entry.score;
        }
      }
      return maxScore;
    } finally {
      rwLock.readLock().unlock();
    }
  }

  /**
   * Returns the best board in the history that has a restore count less than or equal to
   * maxAllowedRestoreCount. Returns null if no such board exists.
   */
  public synchronized RoutingBoard restoreBoard(int maxAllowedRestoreCount) {
    if (maxAllowedRestoreCount <= 0) {
      maxAllowedRestoreCount = Integer.MAX_VALUE;
    }

    rwLock.readLock().lock();

    try {
      // Sort the boards by score
      boards.sort((o1, o2) -> Float.compare(o2.score, o1.score));

      for (BoardHistoryEntry entry : boards) {
        // restoreCount is the number of restores already performed. A budget of 3 therefore
        // allows restoreCount 0, 1, and 2 (three restores), not a fourth when count == 3.
        if (entry.restoreCount < maxAllowedRestoreCount) {
          entry.restoreCount++;
          RoutingBoard restored = (RoutingBoard) BasicBoard.deserialize(entry.board);
          // The baseline is transient: without it, every pre-existing violation counts as new.
          restored.clearanceBaseline = entry.clearanceBaseline;
          return restored;
        }
      }
      return null;
    } finally {
      rwLock.readLock().unlock();
    }
  }

  /** Restores the highest-scoring board in history. */
  public RoutingBoard restoreBestBoard() {
    return restoreBoard(0);
  }

  /** Returns the number of board snapshots in history. */
  public int size() {
    rwLock.readLock().lock();
    try {
      return boards.size();
    } finally {
      rwLock.readLock().unlock();
    }
  }

  /** Returns the rank (1-indexed) of the specified board, or -1 if not found. */
  public int getRank(RoutingBoard board) {
    String hash = board.getHash();
    rwLock.readLock().lock();
    try {
      for (int i = 0; i < boards.size(); i++) {
        if (boards.get(i).hash.equals(hash)) {
          return i + 1;
        }
      }
      return -1;
    } finally {
      rwLock.readLock().unlock();
    }
  }

  private static class BoardHistoryEntry implements Serializable {

    public final byte[] board;
    public final String hash;
    public final float score;
    public final transient ClearanceBaseline clearanceBaseline;
    public int restoreCount;

    public BoardHistoryEntry(RoutingBoard board, RouterSettings routerSettings) {
      this.board = board.serialize(false);
      this.hash = board.getHash();
      this.score = new BoardStatistics(board).getRouterScore(routerSettings);
      // Read after the statistics, which wait for the post-load DRC that builds the baseline.
      this.clearanceBaseline = board.clearanceBaseline;
      this.restoreCount = 0;
    }
  }
}
