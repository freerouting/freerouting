package app.freerouting.drc;

import app.freerouting.board.actions.ItemInfoPrinter;
import app.freerouting.board.model.items.ComponentOutline;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.util.TextManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/** Information of a clearance violation between 2 items. */
public class ClearanceViolation implements ItemInfoPrinter.Printable {

  /** Categorization of clearance violations by item fixability and participant types. */
  public enum Category {
    PIN_TO_PIN,
    /**
     * A fixed via whose copper overlaps the copper of a single-layer (SMD) pad, whatever the nets:
     * between nets it is a short, on the pad's own net it is a via the board rules do not allow in
     * the pad (otherwise it would not be a violation).
     */
    VIA_IN_SMD_PAD,
    PIN_TO_OUTLINE_OR_KEEPOUT,
    FIXED_ROUTE,
    OTHER_UNFIXABLE,
    POTENTIALLY_FIXABLE
  }

  /** The first item of the clearance violation. */
  public final Item firstItem;

  /** The second item of the clearance violation. */
  public final Item secondItem;

  /** The shape of the clearance violation. */
  public final ConvexShape shape;

  /** The layer of the clearance violation. */
  public final int layer;

  public final double expectedClearance;
  public final double actualClearance;

  /**
   * The two items' drill holes are closer than the board's hole-to-hole minimum (KiCad's
   * hole_to_hole), measured edge to edge, not a copper clearance.
   */
  public final boolean holeToHole;

  /** Creates a new instance of ClearanceViolation. */
  public ClearanceViolation(
      Item firstItem,
      Item secondItem,
      ConvexShape shape,
      int layer,
      double expectedClearance,
      double actualClearance) {
    this(firstItem, secondItem, shape, layer, expectedClearance, actualClearance, false);
  }

  /** Creates a new instance of ClearanceViolation including the hole-to-hole flag. */
  public ClearanceViolation(
      Item firstItem,
      Item secondItem,
      ConvexShape shape,
      int layer,
      double expectedClearance,
      double actualClearance,
      boolean holeToHole) {
    this.firstItem = firstItem;
    this.secondItem = secondItem;
    this.shape = shape;
    this.layer = layer;
    this.expectedClearance = expectedClearance;
    this.actualClearance = actualClearance;
    this.holeToHole = holeToHole;
  }

  /**
   * Returns true if neither participant in this clearance violation is routable, meaning the
   * violation cannot be resolved by ripping up or rerouting traces or vias.
   */
  public boolean isUnfixable() {
    return (this.firstItem == null || !this.firstItem.isRoutable())
        && (this.secondItem == null || !this.secondItem.isRoutable());
  }

  /** Categorizes this clearance violation based on participant item types and fixability. */
  public Category getCategory() {
    if (!isUnfixable()) {
      return Category.POTENTIALLY_FIXABLE;
    }
    boolean firstIsPin = this.firstItem instanceof Pin;
    boolean secondIsPin = this.secondItem instanceof Pin;
    if (firstIsPin && secondIsPin) {
      return Category.PIN_TO_PIN;
    }
    if (viaInSmdPad() != null) {
      return Category.VIA_IN_SMD_PAD;
    }
    boolean firstIsOutlineOrKeepout = isOutlineOrKeepout(this.firstItem);
    boolean secondIsOutlineOrKeepout = isOutlineOrKeepout(this.secondItem);
    if ((firstIsPin && secondIsOutlineOrKeepout) || (secondIsPin && firstIsOutlineOrKeepout)) {
      return Category.PIN_TO_OUTLINE_OR_KEEPOUT;
    }
    boolean firstIsRoute = this.firstItem instanceof Trace || this.firstItem instanceof Via;
    boolean secondIsRoute = this.secondItem instanceof Trace || this.secondItem instanceof Via;
    if (firstIsRoute || secondIsRoute) {
      return Category.FIXED_ROUTE;
    }
    return Category.OTHER_UNFIXABLE;
  }

  /**
   * Returns the via of this violation when it is a via whose copper overlaps the copper of an SMD
   * (single-layer) pad on the violation's layer, or {@code null} otherwise.
   */
  public Via viaInSmdPad() {
    Via via;
    Pin pin;
    if (this.firstItem instanceof Via v && this.secondItem instanceof Pin p) {
      via = v;
      pin = p;
    } else if (this.secondItem instanceof Via v && this.firstItem instanceof Pin p) {
      via = v;
      pin = p;
    } else {
      return null;
    }
    if (!pin.drillAllowed() || this.layer < 0) {
      return null;
    }
    Shape viaShape = via.getShapeOnLayer(this.layer);
    Shape padShape = pin.getShapeOnLayer(this.layer);
    if (viaShape == null || padShape == null || !hasPositiveAreaOverlap(viaShape, padShape)) {
      return null;
    }
    return via;
  }

  private static boolean hasPositiveAreaOverlap(Shape a, Shape b) {
    if (a instanceof Circle c1 && b instanceof Circle c2) {
      return c1.center.distance(c2.center) < (double) c1.radius + c2.radius;
    }
    TileShape[] piecesA = a.splitToConvex();
    TileShape[] piecesB = b.splitToConvex();
    if (piecesA == null || piecesB == null) {
      return false;
    }
    for (TileShape pa : piecesA) {
      for (TileShape pb : piecesB) {
        TileShape intersection = pa.intersection(pb);
        if (intersection != null && intersection.dimension() == 2) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean isOutlineOrKeepout(Item item) {
    return item instanceof BoardOutline
        || item instanceof ComponentOutline
        || item instanceof ObstacleArea;
  }

  /**
   * Aggregates the clearance violations of the given items into a single list, sorted by violation
   * severity (largest expected-minus-actual shortfall first). This is the clearance-violation
   * <em>compute</em> that the GUI façade {@code interactive.ClearanceViolations} presents; keeping
   * it here (headless-safe, no GUI/Swing/AWT types) lets the violations of a board be computed
   * without any GUI class (SoC plan Phase 5, D13).
   *
   * <p><strong>Note on double counting:</strong> a violation between items A and B is reported once
   * on each item, so the pair appears twice in this list. Callers that need a deduplicated,
   * whole-board count should use {@link DesignRulesChecker#getAllClearanceViolations()} instead.
   *
   * <p>As a side effect, each item's {@code smallestClearance} field is populated by {@link
   * Item#clearanceViolations()}; read it via {@link #smallestClearance(Collection)} after this
   * call.
   *
   * @param items the board items to aggregate
   * @return the aggregated, severity-sorted violations (never {@code null})
   */
  public static List<ClearanceViolation> aggregateSortedBySeverity(Collection<Item> items) {
    List<ClearanceViolation> violations = new ArrayList<>();
    for (Item item : items) {
      violations.addAll(item.clearanceViolations());
    }
    violations.sort(
        (o1, o2) ->
            -Double.compare(
                o1.expectedClearance - o1.actualClearance,
                o2.expectedClearance - o2.actualClearance));
    return violations;
  }

  /**
   * Returns the smallest clearance among the given items, or {@link Double#MAX_VALUE} if none has
   * been computed. This reads each item's {@code smallestClearance} field, which is populated by
   * {@link Item#clearanceViolations()}; call it after {@link
   * #aggregateSortedBySeverity(Collection)}.
   *
   * @param items the board items to inspect
   * @return the smallest clearance found, or {@link Double#MAX_VALUE} when no positive value exists
   */
  public static double smallestClearance(Collection<Item> items) {
    double smallest = Double.MAX_VALUE;
    for (Item item : items) {
      if ((item.smallestClearance >= 0) && (item.smallestClearance < smallest)) {
        smallest = item.smallestClearance;
      }
    }
    return smallest;
  }

  @Override
  public void printInfo(ItemInfoPrinter printer, Locale locale) {
    TextManager tm = new TextManager(this.getClass(), locale);

    printer.appendBold(tm.getText("clearance_violation_2"));
    printer.append(" " + tm.getText("at") + " ");
    printer.append(shape.centreOfGravity());
    printer.append(", " + tm.getText("width") + " ");
    printer.append(2 * this.shape.smallestRadius());
    printer.append(", " + tm.getText("layer") + " ");
    printer.append(firstItem.board.layerStructure.layers[this.layer].name);
    printer.append(", " + tm.getText("between"));
    printer.newline();
    printer.indent();
    firstItem.printInfo(printer, locale);
    printer.indent();
    secondItem.printInfo(printer, locale);
    printer.newline();
    printer.indent();
    String clearanceViolationInfoExpectedClearance =
        tm.getText(
            "clearanceViolationInfoExpectedClearance",
            "%.4f".formatted(this.expectedClearance / 10000.0),
            "%.4f".formatted(this.actualClearance / 10000.0));
    printer.append(clearanceViolationInfoExpectedClearance);
  }
}
