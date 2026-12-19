package app.freerouting.rules;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * KiCad's hole-to-hole rule. KiCad keeps no copper clearance within a net: two vias of one net, or
 * a via beside a pad of its net, may sit at any distance. What it does keep, between drills of any
 * nets, is the board's hole-to-hole minimum ({@link BoardRules#getMinHoleToHole()}), measured edge
 * to edge. The router checks it where it places or moves a via and the judge reports it ({@link
 * app.freerouting.board.model.items.Via#clearanceViolations()}), so both use the same rule. Only
 * pairs with a via are checked: two pins' holes are the footprint's design, not the router's.
 */
public final class HoleSpacing {

  /** Drilled item and its edge-to-edge clearance gap. */
  public static class TooCloseItem {
    public final DrillItem item;
    public final double gap;

    /** Creates a new TooCloseItem. */
    public TooCloseItem(DrillItem item, double gap) {
      this.item = item;
      this.gap = gap;
    }
  }

  private HoleSpacing() {}

  /** Whether a padstack has a drilled hole: it spans layers or is a bare hole. */
  public static boolean hasHole(Padstack padstack) {
    return padstack != null
        && (padstack.holeOnly || padstack.fromLayer() < padstack.toLayer())
        && padstack.getDrillRadius() > 0;
  }

  /**
   * The edge-to-edge gap between the holes of radii {@code radius1} and {@code radius2} at the two
   * centres, negative where they overlap.
   */
  public static double gap(FloatPoint center1, double radius1, FloatPoint center2, double radius2) {
    return center1.distance(center2) - radius1 - radius2;
  }

  /**
   * Whether a via of {@code padstack} at {@code location} keeps the hole-to-hole minimum from every
   * drilled item on the board.
   */
  public static boolean clear(BasicBoard board, Padstack padstack, Point location) {
    return clear(board, padstack, location, null, null);
  }

  /**
   * Whether a via of {@code padstack} at {@code location} keeps the hole-to-hole minimum from every
   * drilled item on the board except {@code self}.
   */
  public static boolean clear(BasicBoard board, Padstack padstack, Point location, Item self) {
    return clear(board, padstack, location, self, null);
  }

  /**
   * Whether a via of {@code padstack} at {@code location} keeps the hole-to-hole minimum from every
   * drilled item on the board except {@code self} (the via itself, when it moves) and {@code
   * ignore}.
   */
  public static boolean clear(
      BasicBoard board, Padstack padstack, Point location, Item self, Collection<Item> ignore) {
    return clear(board, padstack, location, self, ignore, false, null);
  }

  /**
   * Whether a via of {@code padstack} at {@code location} keeps the hole-to-hole minimum from every
   * drilled item on the board except {@code self}, {@code ignore}, and (when {@code
   * stackedMicroviasAllowed} is {@code true}) coaxially stacked same-net microvias touching only at
   * a single boundary layer.
   */
  public static boolean clear(
      BasicBoard board,
      Padstack padstack,
      Point location,
      Item self,
      Collection<Item> ignore,
      boolean stackedMicroviasAllowed,
      int[] netNumbers) {
    if (board == null || board.rules == null) {
      return true;
    }
    int minimum = board.rules.getMinHoleToHole();
    if (minimum <= 0 || !hasHole(padstack)) {
      return true;
    }
    boolean padstackIsMicrovia = ViaKind.classify(padstack) == ViaKind.MICROVIA;
    return firstTooClose(
            board,
            location.toFloat(),
            padstack.getDrillRadius(),
            padstack.fromLayer(),
            padstack.toLayer(),
            minimum,
            self,
            ignore,
            stackedMicroviasAllowed && padstackIsMicrovia,
            netNumbers)
        == null;
  }

  /**
   * The drilled items whose holes are closer than {@code minimum} to a hole of {@code radius} at
   * {@code center} through layers {@code fromLayer} to {@code toLayer}, with their gaps, in the
   * items' natural order.
   */
  public static List<TooCloseItem> tooClose(
      BasicBoard board,
      FloatPoint center,
      double radius,
      int fromLayer,
      int toLayer,
      double minimum,
      Item self) {
    return tooClose(board, center, radius, fromLayer, toLayer, minimum, self, false, false, null);
  }

  /**
   * Overload of {@link #tooClose(BasicBoard, FloatPoint, double, int, int, double, Item)} that
   * exempts coaxially stacked same-net microvias when {@code stackedMicroviasAllowed} and {@code
   * padstackIsMicrovia} are both {@code true}.
   */
  public static List<TooCloseItem> tooClose(
      BasicBoard board,
      FloatPoint center,
      double radius,
      int fromLayer,
      int toLayer,
      double minimum,
      Item self,
      boolean stackedMicroviasAllowed,
      boolean padstackIsMicrovia,
      int[] netNumbers) {
    List<TooCloseItem> result = new ArrayList<>();
    visit(
        board,
        center,
        radius,
        fromLayer,
        toLayer,
        minimum,
        self,
        null,
        stackedMicroviasAllowed && padstackIsMicrovia,
        netNumbers,
        (item, gap) -> {
          result.add(new TooCloseItem(item, gap));
          return true;
        });
    return result;
  }

  private static DrillItem firstTooClose(
      BasicBoard board,
      FloatPoint center,
      double radius,
      int fromLayer,
      int toLayer,
      double minimum,
      Item self,
      Collection<Item> ignore,
      boolean stackedMicroviaCheck,
      int[] netNumbers) {
    DrillItem[] found = new DrillItem[1];
    visit(
        board,
        center,
        radius,
        fromLayer,
        toLayer,
        minimum,
        self,
        ignore,
        stackedMicroviaCheck,
        netNumbers,
        (item, gap) -> {
          found[0] = item;
          return false;
        });
    return found[0];
  }

  private static void visit(
      BasicBoard board,
      FloatPoint center,
      double radius,
      int fromLayer,
      int toLayer,
      double minimum,
      Item self,
      Collection<Item> ignore,
      boolean stackedMicroviaCheck,
      int[] netNumbers,
      BiPredicate<DrillItem, Double> report) {
    double maxOtherDrill =
        (board != null && board.library != null && board.library.padstacks != null)
            ? board.library.padstacks.getMaxDrillRadius()
            : 0.0;
    int reach = (int) Math.ceil(radius + minimum + maxOtherDrill) + 1;
    IntPoint c = center.round();
    IntBox box = new IntBox(c.x - reach, c.y - reach, c.x + reach, c.y + reach);
    // Only drilled items are read below. Asking the tree for them alone keeps every other item
    // around the hole (traces, areas, keep-outs) out of the exact intersection test with the box.
    // The objects come once each, in the items' natural order, not in the tree's order.
    Set<SearchTreeObject> drilledItems =
        board
            .searchTreeManager
            .getDefaultTree()
            .overlappingObjects(box, -1, object -> object instanceof DrillItem);
    Set<DrillItem> reported = null;
    for (SearchTreeObject drilledItem : drilledItems) {
      DrillItem other = (DrillItem) drilledItem;
      if (other == self || other.lastLayer() < fromLayer || other.firstLayer() > toLayer) {
        continue;
      }
      Padstack otherPadstack = other.getPadstack();
      if (otherPadstack == null || !hasHole(otherPadstack)) {
        continue;
      }
      if (ignore != null && ignore.contains(other)) {
        continue;
      }
      if (stackedMicroviaCheck
          && netNumbers != null
          && netNumbers.length > 0
          && (other.lastLayer() == fromLayer || other.firstLayer() == toLayer)
          && ViaKind.classify(otherPadstack) == ViaKind.MICROVIA
          && sharesSameNet(other, netNumbers)
          && center.distance(other.getCenter().toFloat()) <= 1.0) {
        continue;
      }
      double gap = gap(center, radius, other.getCenter().toFloat(), otherPadstack.getDrillRadius());
      if (gap >= minimum) {
        continue;
      }
      if (reported != null && reported.contains(other)) {
        continue;
      }
      if (reported == null) {
        reported = new HashSet<>();
      }
      reported.add(other);
      if (!report.test(other, gap)) {
        return;
      }
    }
  }

  private static boolean sharesSameNet(DrillItem other, int[] netNumbers) {
    for (int netNo : netNumbers) {
      if (netNo > 0 && other.containsNet(netNo)) {
        return true;
      }
    }
    return false;
  }
}
