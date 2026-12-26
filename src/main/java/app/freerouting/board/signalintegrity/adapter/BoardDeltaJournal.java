package app.freerouting.board.signalintegrity.adapter;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Item;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight LIFO item-level delta journal for rolling back post-route mutations on a
 * thread-confined {@link BasicBoard} without full Java serialization snapshots.
 *
 * <p>Stores only the original removed {@link Item} references and replacement item IDs ({@code
 * O(acceptedMoves)} memory). On {@link #rollback()}, entries are undone in reverse order via {@link
 * BasicBoard#removeItem(Item)} and {@link BasicBoard#insertItem(Item)}, updating {@code
 * ShapeSearchTree}, {@code itemList}, {@code routingLedger()}, {@code revision}, {@code
 * normalContactCache}, and {@code communication.observers} symmetrically.
 *
 * <p><b>Note on monotonic board metadata:</b> {@code BasicBoard.maxTraceHalfWidth} and {@code
 * minTraceHalfWidth} grow monotonically and are not shrunk by item removal/re-insertion; geometry,
 * item IDs, net memberships, {@code FixedState}, {@code routingLedger().incompleteCount()}, and
 * clearance violations are restored equivalently.
 */
public final class BoardDeltaJournal {

  private record Entry(Item removed, int insertedId) {}

  private final BasicBoard board;
  private final List<Entry> entries = new ArrayList<>();
  private boolean rolledBack;

  /** Creates a new journal bound to a single thread-confined {@code board}. */
  public BoardDeltaJournal(BasicBoard board) {
    if (board == null) {
      throw new IllegalArgumentException("board must not be null");
    }
    this.board = board;
  }

  /** Records a committed replacement of {@code removed} by {@code inserted}. */
  public void recordReplacement(Item removed, Item inserted) {
    if (removed == null || inserted == null) {
      return;
    }
    this.entries.add(new Entry(removed, inserted.getId()));
  }

  /** Records a committed removal of {@code removed} with no replacement item. */
  public void recordRemoval(Item removed) {
    if (removed == null) {
      return;
    }
    this.entries.add(new Entry(removed, -1));
  }

  /** Returns the number of recorded mutations awaiting commit or rollback. */
  public int size() {
    return this.entries.size();
  }

  /** Returns {@code true} if no mutations have been recorded. */
  public boolean isEmpty() {
    return this.entries.isEmpty();
  }

  /**
   * Returns a savepoint index representing the current journal depth for partial atomic rollback
   * via {@link #rollbackTo(int)}.
   */
  public int mark() {
    return this.entries.size();
  }

  /**
   * Reverts mutations recorded after {@code mark} in reverse (LIFO) order without permanently
   * disabling this journal, allowing multi-item operators to abort cleanly while keeping earlier
   * accepted edits in the pass.
   *
   * @param mark savepoint previously returned by {@link #mark()}
   * @return the number of replacement entries reverted
   */
  public int rollbackTo(int mark) {
    if (this.rolledBack) {
      throw new IllegalStateException("Cannot call rollbackTo after full rollback()");
    }
    if (mark < 0 || mark > this.entries.size()) {
      throw new IllegalArgumentException(
          "mark out of bounds: " + mark + " (size=" + this.entries.size() + ")");
    }
    int reverted = 0;
    for (int i = this.entries.size() - 1; i >= mark; i--) {
      Entry entry = this.entries.remove(i);
      if (entry.insertedId() >= 0) {
        Item current = this.board.getItem(entry.insertedId());
        if (current != null) {
          this.board.removeItem(current);
        }
      }
      this.board.insertItem(entry.removed());
      reverted++;
    }
    return reverted;
  }

  /** Clears the journal, committing all recorded mutations. */
  public void commit() {
    this.entries.clear();
  }

  /**
   * Reverts all recorded mutations in reverse (LIFO) order. Safe to call multiple times; subsequent
   * calls are no-ops once rolled back or committed.
   *
   * @return the number of replacement entries reverted
   */
  public int rollback() {
    if (this.rolledBack || this.entries.isEmpty()) {
      return 0;
    }
    this.rolledBack = true;
    int reverted = 0;
    for (int i = this.entries.size() - 1; i >= 0; i--) {
      Entry entry = this.entries.get(i);
      if (entry.insertedId() >= 0) {
        Item current = this.board.getItem(entry.insertedId());
        if (current != null) {
          this.board.removeItem(current);
        }
      }
      this.board.insertItem(entry.removed());
      reverted++;
    }
    this.entries.clear();
    return reverted;
  }
}
