package app.freerouting.io.kicad;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.PadOval;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolygonShape;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.kicad.KiCadRuleCondition.Courtyard;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The courtyards of a KiCad board that the copper items of its Specctra design touch, for the
 * courtyard functions of its design rules.
 *
 * <p>KiCad tests the shape of an item on the layer of the rule against the courtyard polygon
 * ({@code collidesWithCourtyard} in {@code pcbnew/pcbexpr_functions.cpp}), after shrinking the
 * courtyard by {@value #KICAD_SHRINK_UM} um ({@code FOOTPRINT::BuildCourtyardCaches} in {@code
 * pcbnew/footprint.cpp}). Here an item touches a courtyard if its copper reaches that far into the
 * courtyard and {@value #MARGIN_UM} um further, and misses it if its copper stays {@value
 * #MARGIN_UM} um away from the courtyard; in between, and wherever its layers disagree, the contact
 * is unknown. The margin, which grows by the sagitta of the segments standing for the arcs of the
 * courtyard, is KiCad's chaining tolerance ({@link KiCadCourtyards#CHAINING_EPSILON_UM}): the
 * shapes of the Specctra design may differ from KiCad's by less. An oval pad is taken as its exact
 * shape, not as the octagon that bounds it. KiCad exports a custom pad as the convex hull of its
 * outline ({@code EXPORT_CUSTOM_PADS_CONVEX_HULL} in {@code specctra_export.cpp}), which may reach
 * past the copper, and names its padstack {@code Cust[<layers>]Pad_}, so a custom pad that is one
 * convex polygon touches a courtyard only if one of its corners, which are on the copper, does; a
 * custom pad that is not convex is not a hull, and is taken as its polygon, as is a pad of any
 * other shape.
 */
final class KiCadCourtyardContacts {

  /** How much KiCad shrinks a courtyard before testing it: its polygonization error, 0.005 mm. */
  static final double KICAD_SHRINK_UM = 5.0;

  /** The width of the band along the courtyard edge where a contact is unknown. */
  static final double MARGIN_UM = KiCadCourtyards.CHAINING_EPSILON_UM;

  /** A convex polygon by its corners: one corner for a point, two for a segment. */
  private record Convex(double[] x, double[] y) {}

  /**
   * The copper of an item on a layer: the points within radius of a convex polygon (a segment for a
   * trace, the centre for a round pad or via). Of a shape that may be wider than the copper, only
   * the corners are copper for sure.
   */
  private record Core(Convex shape, double radius, int layer, boolean cornersOnly) {

    Core(Convex shape, double radius, int layer) {
      this(shape, radius, layer, false);
    }
  }

  /**
   * One side of a courtyard in board coordinates: its convex pieces, those pieces shrunk, the
   * margin, and its bounding box enlarged by the margin; null pieces if it cannot be used.
   */
  private record SideShape(List<Convex> pieces, List<Convex> inner, double margin, double[] box) {}

  private record FootprintShape(
      String reference, String libraryId, SideShape front, SideShape back) {}

  private final BasicBoard board;
  private final List<FootprintShape> footprints = new ArrayList<>();

  KiCadCourtyardContacts(BasicBoard board, KiCadCourtyards courtyards) {
    this.board = board;
    Communication communication = board.communication;
    for (KiCadCourtyards.Footprint footprint : courtyards.footprints()) {
      footprints.add(
          new FootprintShape(
              footprint.reference(),
              footprint.libraryId(),
              sideShape(footprint.front(), communication),
              sideShape(footprint.back(), communication)));
    }
  }

  /** The footprints whose courtyard is not used, by reference. */
  List<String> unusedCourtyards() {
    List<String> result = new ArrayList<>();
    for (FootprintShape footprint : footprints) {
      if (footprint.front().pieces() == null || footprint.back().pieces() == null) {
        result.add(footprint.reference());
      }
    }
    return result;
  }

  /**
   * The courtyards an item may touch, in file order: those that are not missed for sure on both
   * sides; null if the shape of the item cannot be tested.
   */
  List<Courtyard> of(Item item) {
    List<Core> cores = cores(item);
    if (cores == null) {
      return null;
    }
    double[] box = box(cores);
    List<Courtyard> result = new ArrayList<>();
    for (FootprintShape footprint : footprints) {
      Tri front = contact(cores, box, footprint.front());
      Tri back = contact(cores, box, footprint.back());
      if (front != Tri.FALSE || back != Tri.FALSE) {
        result.add(new Courtyard(footprint.reference(), footprint.libraryId(), front, back));
      }
    }
    return List.copyOf(result);
  }

  private static SideShape sideShape(KiCadCourtyards.Side side, Communication communication) {
    if (side.outlines() == null) {
      return new SideShape(null, null, 0, null);
    }
    double margin = communication.physicalToBoard(MARGIN_UM + side.errorUm(), Unit.UM);
    double shrink = communication.physicalToBoard(KICAD_SHRINK_UM, Unit.UM) + margin;
    List<Convex> pieces = new ArrayList<>();
    List<Convex> inner = new ArrayList<>();
    double[] box = {
      Double.POSITIVE_INFINITY,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
      Double.NEGATIVE_INFINITY
    };
    for (KiCadCourtyards.Outline outline : side.outlines()) {
      Point[] corners = new Point[outline.xUm().length];
      for (int i = 0; i < corners.length; i++) {
        // the y axis of KiCad points down, the one of the DSN up
        FloatPoint corner =
            communication.coordinateTransform.dsnToBoard(
                new double[] {
                  Unit.scale(outline.xUm()[i], Unit.UM, communication.unit),
                  Unit.scale(-outline.yUm()[i], Unit.UM, communication.unit)
                });
        corners[i] = corner.round();
        box[0] = Math.min(box[0], corner.x - margin);
        box[1] = Math.min(box[1], corner.y - margin);
        box[2] = Math.max(box[2], corner.x + margin);
        box[3] = Math.max(box[3], corner.y + margin);
      }
      PolygonShape polygon = new PolygonShape(corners);
      TileShape[] split = polygon.borderLineCount() < 3 ? null : polygon.splitToConvex();
      if (split == null) {
        return new SideShape(null, null, 0, null);
      }
      for (TileShape piece : split) {
        pieces.add(convex(piece));
        ConvexShape shrunk = piece.offset(-shrink);
        if (shrunk instanceof TileShape tile && !tile.isEmpty()) {
          inner.add(convex(tile));
        }
      }
    }
    return new SideShape(List.copyOf(pieces), List.copyOf(inner), margin, box);
  }

  private static Convex convex(TileShape tile) {
    FloatPoint[] corners = tile.cornerApproxArr();
    double[] x = new double[corners.length];
    double[] y = new double[corners.length];
    for (int i = 0; i < corners.length; i++) {
      x[i] = corners[i].x;
      y[i] = corners[i].y;
    }
    return new Convex(x, y);
  }

  /**
   * The copper of an item, by layer: the segments of a trace, the shapes of a pin or a via on each
   * of its layers, the convex pieces of a conduction area; null for any other item or shape.
   */
  private List<Core> cores(Item item) {
    List<Core> result = new ArrayList<>();
    if (item instanceof Pin pin) {
      Padstack padstack = pin.getPadstack();
      Component component = board.components.get(pin.getComponentId());
      boolean onFront = component == null || component.placedOnFront() || padstack.placedAbsolute;
      // A custom pad that is not convex is its polygon split into convex pieces, the rest of it
      // inserted beside the pin by the Specctra reader. One that is convex may be wider than the
      // copper: KiCad exports a custom pad as the convex hull of its outline, whose corners only
      // are on the pad, and names its padstack Cust[<layers>]Pad_ (specctra_export.cpp).
      boolean hull = padstack.name != null && padstack.name.startsWith("Cust[");
      boolean[] notConvex = new boolean[padstack.boardLayerCount()];
      for (int padLayer = 0; padLayer < padstack.boardLayerCount(); padLayer++) {
        ConvexShape[] pieces = padstack.getAuxiliaryShapes(padLayer);
        int layer = onFront ? padLayer : padstack.boardLayerCount() - padLayer - 1;
        for (int i = 0; pieces != null && i < pieces.length; i++) {
          Shape piece = pin.transformToBoard(pieces[i]);
          if (piece != null && !addShape(piece, layer, false, result)) {
            return null;
          }
          notConvex[layer] = true;
        }
      }
      for (int layer = pin.firstLayer(); layer <= pin.lastLayer(); layer++) {
        int index = layer - pin.firstLayer();
        PadOval oval = pin.getPlacedOval(index);
        Shape shape = pin.getShape(index);
        if (oval != null) {
          result.add(
              new Core(
                  new Convex(
                      new double[] {oval.start().x, oval.end().x},
                      new double[] {oval.start().y, oval.end().y}),
                  oval.radius(),
                  layer));
        } else if (shape != null && !addShape(shape, layer, hull && !notConvex[layer], result)) {
          return null;
        }
      }
      result.sort(Comparator.comparingInt(Core::layer));
    } else if (item instanceof PolylineTrace trace) {
      Polyline polyline = trace.polyline();
      for (int i = 0; i + 1 < polyline.cornerCount(); i++) {
        FloatPoint a = polyline.cornerApprox(i);
        FloatPoint b = polyline.cornerApprox(i + 1);
        result.add(
            new Core(
                new Convex(new double[] {a.x, b.x}, new double[] {a.y, b.y}),
                trace.getHalfWidth(),
                trace.getLayer()));
      }
    } else if (item instanceof DrillItem drillItem) {
      for (int layer = drillItem.firstLayer(); layer <= drillItem.lastLayer(); layer++) {
        Shape shape = drillItem.getShapeOnLayer(layer);
        if (shape == null) {
          continue;
        }
        if (!addShape(shape, layer, false, result)) {
          return null;
        }
      }
    } else if (item instanceof ConductionArea area) {
      TileShape[] tiles = area.getArea() == null ? null : area.getArea().splitToConvex();
      if (tiles == null) {
        return null;
      }
      for (TileShape tile : tiles) {
        result.add(new Core(convex(tile), 0, area.getLayer()));
      }
    } else {
      return null;
    }
    return result.isEmpty() ? null : result;
  }

  /**
   * Adds the copper of a shape on a layer; with cornersOnly, a convex polygon has only its corners
   * on the copper for sure. False if the shape cannot be tested.
   */
  private static boolean addShape(Shape shape, int layer, boolean cornersOnly, List<Core> result) {
    if (shape instanceof Circle circle) {
      FloatPoint centre = circle.center.toFloat();
      result.add(
          new Core(
              new Convex(new double[] {centre.x}, new double[] {centre.y}), circle.radius, layer));
    } else if (shape instanceof TileShape tile) {
      result.add(new Core(convex(tile), 0, layer, cornersOnly));
    } else if (shape instanceof PolygonShape polygon) {
      TileShape[] tiles = polygon.splitToConvex();
      if (tiles == null) {
        return false;
      }
      for (TileShape tile : tiles) {
        result.add(new Core(convex(tile), 0, layer, cornersOnly && tiles.length == 1));
      }
    } else {
      return false;
    }
    return true;
  }

  /**
   * Whether the copper of an item touches one side of a courtyard, on each of its layers alike;
   * {@code box} is the box of all of its copper.
   */
  private static Tri contact(List<Core> cores, double[] box, SideShape side) {
    if (side.pieces() == null) {
      return Tri.UNKNOWN;
    }
    if (side.pieces().isEmpty() || apart(box, side.box())) {
      return Tri.FALSE;
    }
    Tri result = null;
    int layer = Integer.MIN_VALUE;
    Tri onLayer = Tri.FALSE;
    boolean reached = false;
    for (int i = 0; i <= cores.size(); i++) {
      if (i == cores.size() || cores.get(i).layer() != layer) {
        if (i > 0) {
          Tri layerResult = onLayer == Tri.TRUE ? Tri.TRUE : reached ? Tri.UNKNOWN : Tri.FALSE;
          result = result == null || result == layerResult ? layerResult : Tri.UNKNOWN;
        }
        if (i == cores.size()) {
          break;
        }
        layer = cores.get(i).layer();
        onLayer = Tri.FALSE;
        reached = false;
      }
      Core core = cores.get(i);
      if (onLayer != Tri.TRUE && !apart(box(List.of(core)), side.box())) {
        boolean inside =
            core.cornersOnly()
                ? cornerWithin(core, side.inner())
                : within(core, side.inner(), core.radius());
        if (inside) {
          onLayer = Tri.TRUE;
        } else if (within(core, side.pieces(), core.radius() + side.margin())) {
          reached = true;
        }
      }
    }
    return result;
  }

  /** The box of the copper of the cores: its least x and y, then its greatest x and y. */
  private static double[] box(List<Core> cores) {
    double[] box = {
      Double.POSITIVE_INFINITY,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
      Double.NEGATIVE_INFINITY
    };
    for (Core core : cores) {
      double[] x = core.shape().x();
      double[] y = core.shape().y();
      double r = core.radius();
      for (int i = 0; i < x.length; i++) {
        box[0] = Math.min(box[0], x[i] - r);
        box[1] = Math.min(box[1], y[i] - r);
        box[2] = Math.max(box[2], x[i] + r);
        box[3] = Math.max(box[3], y[i] + r);
      }
    }
    return box;
  }

  /** Whether two boxes have no point in common. */
  private static boolean apart(double[] a, double[] b) {
    return a[2] < b[0] || a[3] < b[1] || a[0] > b[2] || a[1] > b[3];
  }

  private static boolean within(Core core, List<Convex> pieces, double distance) {
    for (Convex piece : pieces) {
      if (distance(core.shape(), piece) <= distance) {
        return true;
      }
    }
    return false;
  }

  /** Whether a corner of the copper lies in one of the pieces. */
  private static boolean cornerWithin(Core core, List<Convex> pieces) {
    double[] x = core.shape().x();
    double[] y = core.shape().y();
    for (int i = 0; i < x.length; i++) {
      Convex corner = new Convex(new double[] {x[i]}, new double[] {y[i]});
      for (Convex piece : pieces) {
        if (distance(corner, piece) <= core.radius()) {
          return true;
        }
      }
    }
    return false;
  }

  /** The distance between two convex polygons, 0 where they overlap. */
  static double distance(Convex a, Convex b) {
    if (overlap(a, b)) {
      return 0;
    }
    double result = Double.POSITIVE_INFINITY;
    for (int i = 0; i < a.x().length; i++) {
      result = Math.min(result, pointToPolygon(a.x()[i], a.y()[i], b));
    }
    for (int i = 0; i < b.x().length; i++) {
      result = Math.min(result, pointToPolygon(b.x()[i], b.y()[i], a));
    }
    return result;
  }

  private static boolean overlap(Convex a, Convex b) {
    for (int i = 0; i < a.x().length; i++) {
      if (inside(a.x()[i], a.y()[i], b)) {
        return true;
      }
    }
    for (int i = 0; i < b.x().length; i++) {
      if (inside(b.x()[i], b.y()[i], a)) {
        return true;
      }
    }
    int na = a.x().length;
    int nb = b.x().length;
    for (int i = 0; i < (na < 2 ? 0 : na == 2 ? 1 : na); i++) {
      int i2 = (i + 1) % na;
      for (int j = 0; j < (nb < 2 ? 0 : nb == 2 ? 1 : nb); j++) {
        int j2 = (j + 1) % nb;
        if (cross(
            a.x()[i], a.y()[i], a.x()[i2], a.y()[i2], b.x()[j], b.y()[j], b.x()[j2], b.y()[j2])) {
          return true;
        }
      }
    }
    return false;
  }

  /** Whether a point is inside or on a convex polygon of at least three corners. */
  private static boolean inside(double px, double py, Convex polygon) {
    int n = polygon.x().length;
    if (n < 3) {
      return false;
    }
    boolean positive = false;
    boolean negative = false;
    for (int i = 0; i < n; i++) {
      int j = (i + 1) % n;
      double side =
          (polygon.x()[j] - polygon.x()[i]) * (py - polygon.y()[i])
              - (polygon.y()[j] - polygon.y()[i]) * (px - polygon.x()[i]);
      positive |= side > 0;
      negative |= side < 0;
    }
    return !(positive && negative);
  }

  /** Whether the segments ab and cd cross or touch. */
  private static boolean cross(
      double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
    double d1 = orientation(cx, cy, dx, dy, ax, ay);
    double d2 = orientation(cx, cy, dx, dy, bx, by);
    double d3 = orientation(ax, ay, bx, by, cx, cy);
    double d4 = orientation(ax, ay, bx, by, dx, dy);
    return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
  }

  private static double orientation(
      double ax, double ay, double bx, double by, double px, double py) {
    return (bx - ax) * (py - ay) - (by - ay) * (px - ax);
  }

  /** The distance from a point to the edges or corners of a polygon. */
  private static double pointToPolygon(double px, double py, Convex polygon) {
    int n = polygon.x().length;
    if (n == 1) {
      return Math.hypot(px - polygon.x()[0], py - polygon.y()[0]);
    }
    double result = Double.POSITIVE_INFINITY;
    for (int i = 0; i < (n == 2 ? 1 : n); i++) {
      int j = (i + 1) % n;
      result =
          Math.min(
              result,
              pointToSegment(
                  px, py, polygon.x()[i], polygon.y()[i], polygon.x()[j], polygon.y()[j]));
    }
    return result;
  }

  private static double pointToSegment(
      double px, double py, double ax, double ay, double bx, double by) {
    double dx = bx - ax;
    double dy = by - ay;
    double lengthSquared = dx * dx + dy * dy;
    double t = lengthSquared == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / lengthSquared;
    t = Math.max(0, Math.min(1, t));
    return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
  }
}
