package app.freerouting.board.searchtree;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.ShapeTree;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.logger.FRLogger;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;

/**
 * The SearchTreeManager manages the search trees used in the auto-router. It is responsible for the
 * creation of the search trees and the insertion and removal of items from the trees. The
 * SearchTreeManager also provides functions to merge and change tree entries for performance
 * reasons.
 */
public class SearchTreeManager {

  private final Collection<ShapeSearchTree> compensatedSearchTrees;
  private final BasicBoard board;
  private ShapeSearchTree defaultTree;
  private boolean clearanceCompensationUsed;

  /** Creates a new instance of SearchTreeManager. */
  public SearchTreeManager(BasicBoard board) {
    this.board = board;
    compensatedSearchTrees = new LinkedList<>();
    defaultTree = new ShapeSearchTree(FortyfiveDegreeBoundingDirections.INSTANCE, board, 0);
    compensatedSearchTrees.add(defaultTree);
    this.clearanceCompensationUsed = false;
  }

  /** Inserts the tree shapes of item into all active search trees. */
  public void insert(Item item) {
    board.noteChange(item);
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      currentTree.insert(item);
    }
    item.setOnTheBoard(true);
  }

  /** Removes all entries of an item from the search trees. */
  public void remove(Item item) {
    if (!item.isOnTheBoard()) {
      return;
    }
    board.noteChange(item);
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {

      ShapeTree.Leaf[] currentTreeEntries = item.getSearchTreeEntries(currentTree);
      {
        if (currentTreeEntries != null) {
          currentTree.remove(currentTreeEntries);
        }
      }
    }
    item.clearSearchTreeEntries();
    item.setOnTheBoard(false);
  }

  /** Returns the default tree used in interactive routing. */
  public ShapeSearchTree getDefaultTree() {
    return defaultTree;
  }

  /**
   * Returns a managed general tree without clearance compensation. This avoids the specialized
   * autoroute trees' area approximations, but retains the general tree's pad and hole envelopes.
   */
  public synchronized ShapeSearchTree getUncompensatedTree() {
    for (ShapeSearchTree tree : compensatedSearchTrees) {
      if (tree.compensatedClearanceClassNo == 0 && tree.getClass() == ShapeSearchTree.class) {
        return tree;
      }
    }
    ShapeSearchTree tree =
        new ShapeSearchTree(FortyfiveDegreeBoundingDirections.INSTANCE, board, 0);
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (Item item = (Item) board.itemList.readObject(it);
        item != null;
        item = (Item) board.itemList.readObject(it)) {
      tree.insert(item);
    }
    compensatedSearchTrees.add(tree);
    return tree;
  }

  public boolean validateEntries(Item item) {
    boolean result = true;
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {

      if (!currentTree.validateEntries(item)) {
        result = false;
      }
    }
    return result;
  }

  /**
   * Returns, if clearance compensation is used for the default tree. This is normally the case, if
   * there exist only the clearance classes null and default in the clearance matrix.
   */
  public boolean isClearanceCompensationUsed() {
    return this.clearanceCompensationUsed;
  }

  /** Sets the usage of clearance compensation to true or false. */
  public void setClearanceCompensationUsed(boolean value) {
    if (this.clearanceCompensationUsed == value) {
      return;
    }

    this.clearanceCompensationUsed = value;
    removeAllBoardItems();
    this.compensatedSearchTrees.clear();
    int compensatedClearanceClassNo;
    if (value) {
      compensatedClearanceClassNo = 1;
    } else {
      compensatedClearanceClassNo = 0;
    }
    defaultTree =
        new ShapeSearchTree(
            FortyfiveDegreeBoundingDirections.INSTANCE, this.board, compensatedClearanceClassNo);
    this.compensatedSearchTrees.add(defaultTree);
    insertAllBoardItems();
  }

  /** Actions to be done, when a value in the clearance matrix is changed interactively. */
  public void clearanceValueChanged() {
    // delete all trees except the default tree
    this.compensatedSearchTrees.removeIf(
        t -> t.compensatedClearanceClassNo != defaultTree.compensatedClearanceClassNo);
    if (this.clearanceCompensationUsed) {
      removeAllBoardItems();
      insertAllBoardItems();
    }
  }

  /** Actions to be done, when a new clearance class is removed interactively. */
  public void clearanceClassRemoved(int no) {
    Iterator<ShapeSearchTree> it = this.compensatedSearchTrees.iterator();
    if (no == defaultTree.compensatedClearanceClassNo) {
      FRLogger.warn("SearchtreeManager.clearance_class_removed: unable to remove default tree");
      return;
    }
    while (it.hasNext()) {
      ShapeSearchTree currentTree = it.next();
      if (currentTree.compensatedClearanceClassNo == no) {
        it.remove();
      }
    }
  }

  /**
   * Returns the tree compensated for the clearance class with number clearanceClassIndex.
   * Initialized the tree, if it is not yet allocated.
   */
  public ShapeSearchTree getAutorouteTree(int clearanceClassIndex) {
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      if (currentTree.compensatedClearanceClassNo == clearanceClassIndex) {
        return currentTree;
      }
    }

    // Create a new ShapeSearchTree object based on the board's settings
    ShapeSearchTree currentAutorouteTree;
    if (this.board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
      // fast algorithm with 90 degree restriction
      currentAutorouteTree = new ShapeSearchTree90Degree(this.board, clearanceClassIndex);
    } else if (this.board.rules.getTraceAngleRestriction() == AngleRestriction.FORTYFIVE_DEGREE) {
      // fast algorithm with 45 degree restriction
      currentAutorouteTree = new ShapeSearchTree45Degree(this.board, clearanceClassIndex);
    } else {
      // slow algorithm or no angle restriction
      currentAutorouteTree =
          new ShapeSearchTree(
              FortyfiveDegreeBoundingDirections.INSTANCE, this.board, clearanceClassIndex);
    }
    this.compensatedSearchTrees.add(currentAutorouteTree);

    Iterator<UndoableObjects.UndoableObjectNode> it = this.board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) this.board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      currentAutorouteTree.insert(currentItem);
    }
    return currentAutorouteTree;
  }

  // The following functions are used internally for performance improvement.

  /** Clears all compensated trees used in the autoroute algorithm apart from the default tree. */
  public void resetCompensatedTrees() {
    this.compensatedSearchTrees.removeIf(t -> t != defaultTree);
  }

  /**
   * Reinsert all items into the search trees. Public because rule changes that affect precalculated
   * tree shapes (e.g. the drill-hole clearance override, applied after the board is loaded) must
   * refresh the shapes of already-inserted items.
   */
  public void reinsertTreeItems() {
    board.noteUnknownChange();
    removeAllBoardItems();
    // Removing clears the tree entries but NOT the precalculated tree shapes cached on each
    // item; without dropping those, re-insertion silently reuses the stale shapes and rule
    // changes (e.g. the drill-hole clearance override) never reach the trees.
    Iterator<UndoableObjects.UndoableObjectNode> it = this.board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) this.board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      currentItem.clearDerivedData();
    }
    insertAllBoardItems();
  }

  private void removeAllBoardItems() {
    if (this.board == null) {
      FRLogger.warn("SearchtreeManager.remove_all_board_items: app.freerouting.board is null");
      return;
    }
    Iterator<UndoableObjects.UndoableObjectNode> it = this.board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) this.board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      this.remove(currentItem);
    }
  }

  private void insertAllBoardItems() {
    if (this.board == null) {
      FRLogger.warn("SearchtreeManager.insert_all_board_items: app.freerouting.board is null");
      return;
    }
    Iterator<UndoableObjects.UndoableObjectNode> it = this.board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) this.board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      currentItem.clearDerivedData();
      this.insert(currentItem);
    }
  }

  /**
   * Merges the tree entries from fromTrace in front of toTrace. Special implementation for combine
   * trace for performance reasons.
   */
  public void mergeEntriesInFront(
      PolylineTrace fromTrace,
      PolylineTrace toTrace,
      Polyline joinedPolyline,
      int fromEntryNo,
      int toEntryNo) {
    board.noteChange(fromTrace);
    board.noteChange(toTrace);
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      currentTree.mergeEntriesInFront(fromTrace, toTrace, joinedPolyline, fromEntryNo, toEntryNo);
    }
  }

  /**
   * Merges the tree entries from fromTrace to the end of toTrace. Special implementation for
   * combine trace for performance reasons.
   */
  public void mergeEntriesAtEnd(
      PolylineTrace fromTrace,
      PolylineTrace toTrace,
      Polyline joinedPolyline,
      int fromEntryNo,
      int toEntryNo) {
    board.noteChange(fromTrace);
    board.noteChange(toTrace);
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      currentTree.mergeEntriesAtEnd(fromTrace, toTrace, joinedPolyline, fromEntryNo, toEntryNo);
    }
  }

  /**
   * Changes the tree entries from keepAtStartCount + 1 to newShapeCount - 1 - keepAtEndCount to
   * changedEntries. Special implementation for change_trace for performance reasons
   */
  public void changeEntries(
      PolylineTrace obj, Polyline newPolyline, int keepAtStartCount, int keepAtEndCount) {
    // the trace as it is, and as it will be
    board.noteChange(obj);
    board.noteChange(
        newPolyline.boundingBox().offset(obj.getHalfWidth() + 1),
        obj.firstLayer(),
        obj.lastLayer());
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      currentTree.changeEntries(obj, newPolyline, keepAtStartCount, keepAtEndCount);
    }
  }

  /** Returns true if item has search-tree entries in every active search tree. */
  public boolean hasEntriesInAllTrees(Item item) {
    if (item == null) {
      return false;
    }
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      if (item.getSearchTreeEntries(currentTree) == null) {
        return false;
      }
    }
    return true;
  }

  /**
   * Transfers tree entries from fromTrace to start and endPiece after a middle piece was cut out.
   * Special implementation for ShapeTraceEntries.fast_cutout_trace for performance reasons.
   */
  void reuseEntriesAfterCutout(
      PolylineTrace fromTrace, PolylineTrace startPiece, PolylineTrace endPiece) {
    board.noteChange(fromTrace);
    for (ShapeSearchTree currentTree : compensatedSearchTrees) {
      if (fromTrace.getSearchTreeEntries(currentTree) == null) {
        currentTree.insert(startPiece);
        currentTree.insert(endPiece);
      } else {
        currentTree.reuseEntriesAfterCutout(fromTrace, startPiece, endPiece);
      }
    }
  }
}
