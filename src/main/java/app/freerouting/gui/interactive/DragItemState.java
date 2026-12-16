package app.freerouting.gui.interactive;

import app.freerouting.board.actions.MoveComponent;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.Component;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.gui.workspace.GuiBoardManager;
import java.awt.Rectangle;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Class for interactive dragging items with the mouse on a routing board. */
public class DragItemState extends DragState {

  private static final int MAX_STEP_ITERATIONS = 500;

  private final Item itemToMove;

  /** Creates a new instance of DragItemState. */
  protected DragItemState(
      Item itemToMove,
      FloatPoint location,
      InteractiveState parentState,
      GuiBoardManager boardHandling) {
    super(location, parentState, boardHandling);
    this.itemToMove = itemToMove;
  }

  @Override
  public void displayDefaultMessage() {
    hdlg.screenMessages.setStatusMessage(tm.getText("dragging_item"));
  }

  /**
   * Moves the items of the group to the specified location.
   *
   * @return the parent state if an error occurred while moving; otherwise, this state
   */
  @Override
  public InteractiveState moveTo(FloatPoint toLocation) {
    IntPoint roundedLocation = toLocation.round();
    IntPoint fromLocation = this.previousLocation.round();
    if (roundedLocation.equals(fromLocation)) {
      return this;
    }
    if (isItemOrComponentFixed(itemToMove, hdlg)) {
      hdlg.screenMessages.setStatusMessage("Please unfix item before dragging");
      return this;
    }
    Vector targetRelCoor = snapToComponentGrid(roundedLocation.differenceBy(fromLocation));
    IntPoint snappedTarget = fromLocation.translateBy(targetRelCoor).toFloat().round();
    AngleRestriction angleRestriction = hdlg.getRoutingBoard().rules.getTraceAngleRestriction();
    if (angleRestriction == AngleRestriction.NINETY_DEGREE) {
      snappedTarget = snappedTarget.orthogonalProjection(fromLocation);
    } else if (angleRestriction == AngleRestriction.FORTYFIVE_DEGREE) {
      snappedTarget = snappedTarget.fortyfiveDegreeProjection(fromLocation);
    }
    targetRelCoor = snappedTarget.differenceBy(fromLocation);
    if (targetRelCoor.isZero()) {
      return this;
    }

    Collection<Item> movedItems =
        itemToMove.getComponentId() > 0
            ? hdlg.getRoutingBoard().getComponentItems(itemToMove.getComponentId())
            : List.of(itemToMove);
    IntBox oldBox = null;
    boolean anyMoved = false;
    Vector remaining = targetRelCoor;
    int pullTightWidth = hdlg.getWorkspaceSettings().getTracePullTightRegionWidth();
    int pullTightAccuracy = hdlg.getWorkspaceSettings().getTracePullTightAccuracy();

    for (int step = 0; step < MAX_STEP_ITERATIONS && !remaining.isZero(); step++) {
      Vector stepVec = remaining;
      double length = stepVec.lengthApprox();
      MoveComponent moveComponent = null;
      boolean shoveOk = false;
      for (int i = 0; i < 2; i++) {
        moveComponent = new MoveComponent(itemToMove, stepVec, 99, 5);
        if (moveComponent.check()) {
          shoveOk = true;
          break;
        }
        if (i == 0) {
          // reduce evtl. the shove distance to make the check shove function
          // work properly, if more than 1 trace have to be shoved.
          double sampleWidth = 2 * hdlg.getRoutingBoard().getMinTraceHalfWidth();
          double minDrillWidth = moveComponent.getMinDrillItemWidthWithTraces();
          if (minDrillWidth > 0 && sampleWidth >= minDrillWidth) {
            sampleWidth = Math.max(1.0, minDrillWidth - 1.0);
          }
          if (length > sampleWidth) {
            stepVec = stepVec.changeLengthApprox(sampleWidth);
            if (stepVec.isZero()) {
              break;
            }
          } else {
            break;
          }
        }
      }
      if (!shoveOk) {
        break;
      }
      if (!this.somethingDragged) {
        // initialisations for the first time dragging
        this.observersActivated = !hdlg.getRoutingBoard().observersActive();
        if (this.observersActivated) {
          hdlg.getRoutingBoard().startNotifyObservers();
        }
        // make the situation restorable by undo
        hdlg.getRoutingBoard().generateSnapshot();
        this.somethingDragged = true;
      }
      if (!anyMoved) {
        oldBox = computeDragBounds(movedItems);
        anyMoved = true;
      }
      if (!moveComponent.insert(pullTightWidth, pullTightAccuracy)) {
        // an insert error occurred, end the drag state
        return this.returnState;
      }
      this.previousLocation = this.previousLocation.add(stepVec.toFloat());
      Vector nextRemaining = remaining.add(stepVec.negate());
      if (nextRemaining.lengthApprox() >= length) {
        break;
      }
      remaining = nextRemaining;
    }

    if (anyMoved) {
      IntBox newBox = computeDragBounds(movedItems);
      IntBox changedBox = oldBox.union(newBox);
      IntBox updateBox = hdlg.getRoutingBoard().getGraphicsUpdateBox();
      if (updateBox != null && !updateBox.isEmpty()) {
        changedBox = changedBox.union(updateBox);
      }
      hdlg.getRoutingBoard().resetGraphicsUpdateBox();

      IntBox offsetBox = changedBox.offset(hdlg.getRoutingBoard().rules.getMaxTraceHalfWidth());
      Rectangle screenRect = hdlg.graphicsContext.coordinateTransform.boardToScreen(offsetBox);
      int padding = 20;
      if (itemToMove.getComponentId() > 0) {
        Component comp = hdlg.getRoutingBoard().components.get(itemToMove.getComponentId());
        if (comp != null && comp.getPartNumber() != null && !comp.getPartNumber().isEmpty()) {
          padding = Math.max(padding, comp.getPartNumber().length() * 8);
        }
      }
      screenRect.x -= padding;
      screenRect.y -= padding;
      screenRect.width += 2 * padding;
      screenRect.height += 2 * padding;
      hdlg.repaint(screenRect);
    }
    return this;
  }

  private Vector snapToComponentGrid(Vector vector) {
    if (itemToMove.getComponentId() <= 0) {
      return vector;
    }
    int horizontalGrid = hdlg.getWorkspaceSettings().getHorizontalComponentGrid();
    int verticalGrid = hdlg.getWorkspaceSettings().getVerticalComponentGrid();
    if (horizontalGrid <= 0 && verticalGrid <= 0) {
      return vector;
    }
    Component comp = hdlg.getRoutingBoard().components.get(itemToMove.getComponentId());
    if (comp == null) {
      return vector;
    }
    Point newComponentLocation = comp.getLocation().translateBy(vector);
    IntPoint roundedComponentLocation =
        newComponentLocation.toFloat().roundToGrid(horizontalGrid, verticalGrid);
    Vector adjustment = roundedComponentLocation.differenceBy(newComponentLocation);
    return vector.add(adjustment);
  }

  private IntBox computeDragBounds(Collection<Item> movedItems) {
    IntBox box = hdlg.getRoutingBoard().getBoundingBox(movedItems);
    if (itemToMove.getComponentId() > 0) {
      Component comp = hdlg.getRoutingBoard().components.get(itemToMove.getComponentId());
      if (comp != null) {
        IntPoint p = comp.getLocation().toFloat().round();
        box = box.union(new IntBox(p, p));
      }
    }
    return box;
  }

  @Override
  public InteractiveState buttonReleased() {
    if (this.observersActivated) {
      hdlg.getRoutingBoard().endNotifyObservers();
      this.observersActivated = false;
    }
    if (somethingDragged) {
      // Update the incompletes for the nets of the moved items.
      if (itemToMove.getComponentId() == 0) {
        for (int i = 0; i < itemToMove.netCount(); i++) {
          hdlg.updateRatsnest(itemToMove.getNetNumber(i));
        }
      } else {
        Collection<Item> movedItems =
            hdlg.getRoutingBoard().getComponentItems(itemToMove.getComponentId());
        Set<Integer> changedNets = new TreeSet<>();
        for (Item currentMovedItem : movedItems) {
          for (int i = 0; i < currentMovedItem.netCount(); i++) {
            changedNets.add(currentMovedItem.getNetNumber(i));
          }
        }
        for (Integer currentNetNumber : changedNets) {
          hdlg.updateRatsnest(currentNetNumber);
        }
      }
      hdlg.getRoutingBoard().resetGraphicsUpdateBox();
    } else {
      hdlg.showRatsnest();
    }
    hdlg.screenMessages.setStatusMessage("");
    hdlg.repaint();
    return this.returnState;
  }
}
