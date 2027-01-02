package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PlacementTransform;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.rules.Net;
import app.freerouting.rules.RfLayoutKind;
import app.freerouting.rules.RfPartKind;
import app.freerouting.settings.RfSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * In-memory copy of the board used by layout placement. Geometry and netlist are read once, every
 * trial only changes numbers here, and the result is written to the board once. Moving parts on the
 * board itself for each trial rebuilt the outline edge windows every time.
 *
 * <p>Coordinates are millimetres in the board frame, with y pointing up. A movable part occupies
 * the bounding box of its courtyard at the chosen rotation.
 */
final class RfPlacementModel {

  // Smallest gap between courtyards, so that rounding never makes two of them touch.
  static final double GAP_MM = 0.1;
  // Caps the first copper margin. Larger high-voltage clearances would block whole boards.
  private static final double MAX_COPPER_CLEARANCE_MM = 2.0;
  // Stands in for a missing courtyard, like the usual nominal courtyard excess.
  private static final double FALLBACK_MARGIN_MM = 0.25;
  // Room between parts and the wall of a shield can, enough for the wall and one clearance.
  private static final double CAN_PAD_MARGIN_MM = 0.4;
  private static final double CAN_MIN_INSET_MM = 0.5;
  // Search grid for a free place: fine near the target, coarser over the rest of the board.
  private static final double GRID_MM = 0.5;
  private static final double FINE_GRID_MM = 0.25;
  private static final double FINE_RANGE_MM = 3.0;

  final RoutingJob job;
  final double scale;
  final double[] rotations;
  final double step;
  final List<Part> parts = new ArrayList<>();
  final List<NetLink> nets = new ArrayList<>();
  final List<Term> terms = new ArrayList<>();
  final Map<Part, List<double[]>> links = new HashMap<>();
  final List<double[]> obstacles = new ArrayList<>();
  final List<double[][]> outline = new ArrayList<>();
  final double[] bounds = emptyBox();
  final double clearance;
  final double rfWeight;
  final double supplyWeight;
  final double decouplingWeight;
  final double pageWeight;
  final double rfSeparation;
  // Rail net of each capacitor that the decoupling identifier found, by component id.
  final Map<Integer, Integer> decoupling = new HashMap<>();
  RfPlacementNets roles;
  RfPlacementRoom room;
  // Turns the ring of page centres for alternative starting layouts.
  double pageTurn;
  java.util.Random pageJitter;
  private boolean rectangular;
  private double[][] fineOffsets;
  private double[][] coarseOffsets;

  /** One component. */
  static final class Part {
    Component component;
    String name;
    String kind;
    // Kind as the trained networks know it.
    String modelKind;
    boolean thermistor;
    String page = "";
    int index;
    boolean movable;
    boolean can;
    boolean front;
    boolean through;
    boolean hasCourtyard;
    double mirror = 1.0;
    double startX;
    double startY;
    double startRot;
    double posX;
    double posY;
    int rot;
    boolean active;
    boolean placed;
    double[] local = emptyBox();
    double[] localInner;
    final List<Pad> pads = new ArrayList<>();
    // Holes and keepouts of the part: local box, box relative to the start, clearance class.
    final List<double[]> holes = new ArrayList<>();
    final List<NetLink> nets = new ArrayList<>();
    final List<Term> terms = new ArrayList<>();
    List<double[]> fixedBoxes;
    double[][] boxes;
    double[][] innerBoxes;
    double[][] padX;
    double[][] padY;
    final double[] box = new double[4];
    double area;
    Part host;
    Group group;
    double seedX = Double.NaN;
    double seedY = Double.NaN;
    int seedRot;
    int connections;
    RfPlacementRoom.Copper copper;
    double room;
    double demand;
    double reach;
    boolean squeezed;

    double centreX() {
      return (box[0] + box[2]) / 2.0;
    }

    double centreY() {
      return (box[1] + box[3]) / 2.0;
    }

    double padAtX(Pad pad) {
      return posX + padX[rot][pad.index];
    }

    double padAtY(Pad pad) {
      return posY + padY[rot][pad.index];
    }

    boolean isIc() {
      return "ic".equals(kind) || "transistor".equals(kind);
    }

    boolean hasSeed() {
      return !Double.isNaN(seedX);
    }
  }

  /** One pad of a part, in local coordinates at rotation 0. */
  static final class Pad {
    Part part;
    int index;
    int id;
    double posX;
    double posY;
    double[] box;
    double[] startBox;
    String number = "";
    String function = "";
    boolean typed;
    boolean passive;
    boolean power;
    boolean ground;
    NetLink net;
    // Supply net that is carried by a plane. It adds no length but still needs decoupling.
    NetLink planeRail;
  }

  /** One net that counts as a connection. */
  static final class NetLink {
    int number;
    String name;
    boolean rf;
    boolean supply;
    boolean power;
    boolean powered;
    boolean plane;
    boolean ground;
    double weight;
    double cost;
    final List<Pad> pads = new ArrayList<>();
    final List<Part> parts = new ArrayList<>();
  }

  /** Parts of one schematic page. */
  static final class Group {
    String name;
    final List<Part> members = new ArrayList<>();
    Part main;
    double posX;
    double posY;
    double radius;
    // Radius used to keep page centres apart, reduced when all pages exceed the board.
    double pitch;
    boolean anchored;
  }

  /** A cost term beyond plain connection length. */
  abstract static class Term {
    final List<Part> parts = new ArrayList<>();
    double cost;

    abstract double compute();
  }

  /** Saved poses of every part. */
  record State(
      double[] posX,
      double[] posY,
      int[] rot,
      boolean[] active,
      boolean[] placed,
      Part[] host,
      boolean[] squeezed) {}

  private RfPlacementModel(RoutingJob job) {
    this.job = job;
    this.scale = job.board.communication.getResolution(Unit.MM);
    Integer configured = job.routerSettings.rf.layoutRotationStep;
    this.step = configured == null || configured <= 0 ? 90.0 : configured;
    this.rotations = RfPlacementGeometry.allowedRotations(step);
    this.clearance = RfPlacementGeometry.edgeClearanceMm(job);
    RfSettings rf = job.routerSettings.rf;
    RfSettings base = new DefaultSettings().getSettings().rf;
    this.rfWeight = setting(rf.layoutRfWeight, base.layoutRfWeight);
    this.supplyWeight = setting(rf.layoutSupplyWeight, base.layoutSupplyWeight);
    this.decouplingWeight = setting(rf.layoutDecouplingWeight, base.layoutDecouplingWeight);
    this.pageWeight = setting(rf.layoutPageWeight, base.layoutPageWeight);
    this.rfSeparation = setting(rf.layoutRfSeparationMm, base.layoutRfSeparationMm);
  }

  private static double setting(Double value, double fallback) {
    return value == null || !Double.isFinite(value) || value < 0.0 ? fallback : value;
  }

  /** Reads the board. Returns null when the outline cannot be used. */
  static RfPlacementModel build(RoutingJob job) {
    RfPlacementModel model = new RfPlacementModel(job);
    if (!model.readOutline()) {
      return null;
    }
    model.readObstacles();
    model.readParts();
    model.readNets();
    model.room = new RfPlacementRoom(model);
    return model;
  }

  private boolean readOutline() {
    BoardOutline boardOutline = job.board.getOutline();
    if (boardOutline == null) {
      return false;
    }
    for (int i = 0; i < boardOutline.shapeCount(); i++) {
      FloatPoint[] corners = boardOutline.getShape(i).cornerApproxArr();
      if (corners == null || corners.length < 3) {
        continue;
      }
      double[][] polygon = new double[corners.length][];
      for (int k = 0; k < corners.length; k++) {
        polygon[k] = new double[] {snap(corners[k].x / scale), snap(corners[k].y / scale)};
        extend(bounds, polygon[k][0], polygon[k][1]);
      }
      outline.add(polygon);
    }
    if (outline.isEmpty() || bounds[2] - bounds[0] < 1.0e-6 || bounds[3] - bounds[1] < 1.0e-6) {
      return false;
    }
    rectangular = outline.size() == 1 && isRectangle(outline.get(0));
    return true;
  }

  private static boolean isRectangle(double[][] polygon) {
    double[] box = emptyBox();
    for (double[] point : polygon) {
      extend(box, point[0], point[1]);
    }
    for (double[] point : polygon) {
      boolean edgeX = Math.abs(point[0] - box[0]) < 1.0e-6 || Math.abs(point[0] - box[2]) < 1.0e-6;
      boolean edgeY = Math.abs(point[1] - box[1]) < 1.0e-6 || Math.abs(point[1] - box[3]) < 1.0e-6;
      if (!edgeX || !edgeY) {
        return false;
      }
    }
    return true;
  }

  private void readObstacles() {
    for (Item item : job.board.getItems()) {
      if (item.getClass() != ObstacleArea.class
          || item.getComponentId() > 0
          || item.getFixedState() != FixedState.SYSTEM_FIXED) {
        continue;
      }
      double[] box = boxMm(item.boundingBox());
      if (box[2] - box[0] > (bounds[2] - bounds[0]) / 2.0
          || box[3] - box[1] > (bounds[3] - bounds[1]) / 2.0) {
        continue;
      }
      boolean known = false;
      for (double[] other : obstacles) {
        known |= Arrays.equals(other, box);
      }
      if (!known) {
        obstacles.add(box);
      }
    }
    obstacles.sort(Arrays::compare);
  }

  /**
   * Rounds to whole micrometres, so that the same board read from DSN and from the live plugin
   * gives the same numbers.
   */
  static double snap(double mm) {
    return Math.round(mm * 1000.0) / 1000.0 + 0.0;
  }

  private static double[] snap(double[] values) {
    for (int i = 0; i < values.length; i++) {
      values[i] = snap(values[i]);
    }
    return values;
  }

  private double[] boxMm(IntBox box) {
    return snap(
        new double[] {box.ll.x / scale, box.ll.y / scale, box.ur.x / scale, box.ur.y / scale});
  }

  private String netName(Item item) {
    if (item.netCount() == 0) {
      return "";
    }
    Net net = job.board.rules.nets.get(item.getNetNumber(0));
    return net == null || net.name == null ? "" : net.name;
  }

  private static String pinName(Item item) {
    if (item instanceof Pin pin && pin.name() != null) {
      // DSN export adds a suffix such as "@1" to repeated pad names.
      int at = pin.name().indexOf('@');
      return at < 0 ? pin.name() : pin.name().substring(0, at);
    }
    return "";
  }

  private void readParts() {
    RoutingBoard board = job.board;
    Map<Integer, List<Item>> items = new HashMap<>();
    for (Item item : board.getItems()) {
      if (item.getComponentId() > 0) {
        items.computeIfAbsent(item.getComponentId(), _ -> new ArrayList<>()).add(item);
      }
    }
    for (int i = 1; i <= board.components.count(); i++) {
      Component component = board.components.get(i);
      if (component == null || !component.isPlaced() || component.getExactLocation() == null) {
        continue;
      }
      Part part = new Part();
      part.component = component;
      part.name = component.name == null ? "" : component.name;
      part.modelKind =
          RfLayoutKind.of(
              part.name,
              component.getPackage() == null ? "" : component.getPackage().name,
              component.getPartNumber());
      part.can = RfPagePlacement.isCan(job, component);
      part.movable = RfLayoutPlacement.mayMove(job, component);
      part.front = component.placedOnFront();
      part.page = RfPagePlacement.pageOf(job, component);
      if (!part.front && board.components.getFlipStyleRotateFirst()) {
        part.mirror = -1.0;
      }
      part.startX = snap(component.getExactLocation().x / scale);
      part.startY = snap(component.getExactLocation().y / scale);
      part.startRot = component.getRotationInDegree();
      List<Item> own = items.getOrDefault(component.id, new ArrayList<>());
      // The order must not depend on item numbers, which differ between input formats.
      own.sort(
          Comparator.comparing(RfPlacementModel::pinName)
              .thenComparingDouble(item -> snap(item.boundingBox().ll.x / scale))
              .thenComparingDouble(item -> snap(item.boundingBox().ll.y / scale))
              .thenComparingDouble(item -> snap(item.boundingBox().ur.x / scale))
              .thenComparingDouble(item -> snap(item.boundingBox().ur.y / scale))
              .thenComparing(this::netName)
              .thenComparingInt(Item::firstLayer)
              .thenComparingInt(Item::lastLayer));
      readGeometry(part, own);
      classify(part);
      parts.add(part);
    }
    parts.sort(
        Comparator.comparing((Part part) -> part.name)
            .thenComparingDouble(p -> p.startX)
            .thenComparingDouble(p -> p.startY)
            .thenComparingDouble(p -> p.startRot));
    for (int i = 0; i < parts.size(); i++) {
      parts.get(i).index = i;
    }
  }

  private void classify(Part part) {
    KiCadFootprintPages.Details details = details(job, part.component);
    boolean powered = false;
    if (details != null) {
      for (Pad pad : part.pads) {
        KiCadFootprintPages.PinData data = details.pins().get(pad.number);
        if (data != null) {
          pad.function = data.function();
          pad.typed = !data.type().isEmpty();
          pad.passive = data.type().startsWith("passive");
          pad.power = data.power();
          powered |= pad.power;
        }
      }
    }
    String footprint = footprintOf(job, part.component);
    String value = valueOf(job, part.component);
    part.kind = RfPartKind.of(part.name, footprint, value, part.pads.size(), powered);
    part.thermistor =
        part.pads.size() <= 4
            && RfPartKind.isThermistor(
                part.name, footprint, value, details == null ? "" : details.description());
  }

  private static KiCadFootprintPages.Details details(RoutingJob job, Component component) {
    return job.kicadFootprintPages == null ? null : job.kicadFootprintPages.details(component.name);
  }

  static String footprintOf(RoutingJob job, Component component) {
    KiCadFootprintPages.Details details = details(job, component);
    if (details != null && !details.footprint().isEmpty()) {
      return details.footprint();
    }
    return component.getPackage() == null ? "" : component.getPackage().name;
  }

  static String valueOf(RoutingJob job, Component component) {
    KiCadFootprintPages.Details details = details(job, component);
    return details != null && !details.value().isEmpty()
        ? details.value()
        : component.getPartNumber();
  }

  private double[] toLocal(Part part, double x, double y) {
    double angle = Math.toRadians(-part.mirror * part.startRot);
    double cos = StrictMath.cos(angle);
    double sin = StrictMath.sin(angle);
    double dx = x - part.startX;
    double dy = y - part.startY;
    return new double[] {snap(dx * cos - dy * sin), snap(dx * sin + dy * cos)};
  }

  /** Placement of the part at rotation 0, so that off-angle parts keep exact pad geometry. */
  private PlacementTransform upright(Part part) {
    return new PlacementTransform(
        FloatPoint.ZERO, 0.0, !part.front, job.board.components.getFlipStyleRotateFirst());
  }

  private Package.Pin packagePin(Part part, Pin pin) {
    Package pack = part.component.getPackage();
    return pack == null ? null : pack.getPin(pin.getPinIndex());
  }

  private double[] pinCentre(Part part, Pin pin, FloatPoint centre) {
    Package.Pin own = packagePin(part, pin);
    if (own == null) {
      return toLocal(part, centre.x / scale, centre.y / scale);
    }
    FloatPoint at = upright(part).point(own.getExactRelativeLocation());
    return new double[] {snap(at.x / scale), snap(at.y / scale)};
  }

  private double[] pinBox(Part part, Pin pin, double[] box) {
    Package.Pin own = packagePin(part, pin);
    Padstack padstack = pin.getPadstack();
    if (own == null || padstack == null || padstack.placedAbsolute) {
      return localBox(part, box);
    }
    PlacementTransform transform = upright(part);
    double[] result = emptyBox();
    for (int layer = 0; layer < padstack.boardLayerCount(); layer++) {
      extendBy(result, padstack.getShape(layer), transform, own);
      ConvexShape[] extra = padstack.getAuxiliaryShapes(layer);
      if (extra != null) {
        for (ConvexShape shape : extra) {
          extendBy(result, shape, transform, own);
        }
      }
    }
    return result[0] > result[2] ? localBox(part, box) : snap(result);
  }

  private void extendBy(
      double[] box, ConvexShape shape, PlacementTransform transform, Package.Pin own) {
    if (shape == null || shape.isEmpty()) {
      return;
    }
    IntBox b = shape.boundingBox();
    FloatPoint[] corners =
        shape instanceof Circle
            ? new FloatPoint[] {
              new FloatPoint(b.ll.x, b.ll.y),
              new FloatPoint(b.ur.x, b.ll.y),
              new FloatPoint(b.ur.x, b.ur.y),
              new FloatPoint(b.ll.x, b.ur.y)
            }
            : shape.cornerApproxArr();
    for (FloatPoint corner : corners) {
      FloatPoint at =
          transform.padPoint(corner, own.getExactRelativeLocation(), own.rotationInDegree);
      extend(box, at.x / scale, at.y / scale);
    }
  }

  private double[] localBox(Part part, double[] box) {
    final double[] centre = toLocal(part, (box[0] + box[2]) / 2.0, (box[1] + box[3]) / 2.0);
    double angle = Math.toRadians(part.startRot);
    double cos = Math.abs(StrictMath.cos(angle));
    double sin = Math.abs(StrictMath.sin(angle));
    double width = box[2] - box[0];
    double height = box[3] - box[1];
    double det = cos * cos - sin * sin;
    double localWidth;
    double localHeight;
    if (Math.abs(det) > 0.5) {
      localWidth = (width * cos - height * sin) / det;
      localHeight = (height * cos - width * sin) / det;
    } else {
      localWidth = Math.min(width, height);
      localHeight = localWidth;
    }
    localWidth = Math.max(0.0, localWidth);
    localHeight = Math.max(0.0, localHeight);
    return snap(
        new double[] {
          centre[0] - localWidth / 2.0,
          centre[1] - localHeight / 2.0,
          centre[0] + localWidth / 2.0,
          centre[1] + localHeight / 2.0
        });
  }

  private void readGeometry(Part part, List<Item> own) {
    List<List<double[]>> courtyards =
        RfPlacementGeometry.transformedCourtyards(job, part.component, job.layoutCourtyardOrigins);
    part.hasCourtyard = !courtyards.isEmpty();
    List<double[][]> polygons = new ArrayList<>();
    for (List<double[]> courtyard : courtyards) {
      double[][] polygon = new double[courtyard.size()][];
      for (int i = 0; i < polygon.length; i++) {
        polygon[i] = new double[] {courtyard.get(i)[0] / scale, courtyard.get(i)[1] / scale};
        double[] local = toLocal(part, polygon[i][0], polygon[i][1]);
        extend(part.local, local[0], local[1]);
      }
      polygons.add(polygon);
    }
    double[] world = emptyBox();
    double[] padUnion = emptyBox();
    for (Item item : own) {
      IntBox itemBox = item.boundingBox();
      if (itemBox == null || itemBox.ll.x > itemBox.ur.x) {
        continue;
      }
      double[] box = boxMm(itemBox);
      extend(world, box[0], box[1]);
      extend(world, box[2], box[3]);
      double[] local = item instanceof Pin pin ? pinBox(part, pin, box) : localBox(part, box);
      if (!part.hasCourtyard) {
        extend(part.local, local[0] - FALLBACK_MARGIN_MM, local[1] - FALLBACK_MARGIN_MM);
        extend(part.local, local[2] + FALLBACK_MARGIN_MM, local[3] + FALLBACK_MARGIN_MM);
      }
      if (isHole(item)) {
        double[] hole = new double[9];
        System.arraycopy(local, 0, hole, 0, 4);
        hole[4] = snap(box[0] - part.startX);
        hole[5] = snap(box[1] - part.startY);
        hole[6] = snap(box[2] - part.startX);
        hole[7] = snap(box[3] - part.startY);
        hole[8] = 1;
        if (part.holes.stream().noneMatch(other -> Arrays.equals(other, hole))) {
          part.holes.add(hole);
        }
        part.through = true;
        continue;
      }
      if (item instanceof Pin pin) {
        FloatPoint centre = pin.getCenter().toFloat();
        final double[] at = pinCentre(part, pin, centre);
        Pad pad = new Pad();
        pad.part = part;
        pad.index = part.pads.size();
        pad.id = pin.getId();
        pad.number = pinName(pin);
        pad.posX = at[0];
        pad.posY = at[1];
        pad.box = local;
        pad.startBox =
            new double[] {
              box[0] - part.startX, box[1] - part.startY, box[2] - part.startX, box[3] - part.startY
            };
        part.pads.add(pad);
        extend(padUnion, local[0], local[1]);
        extend(padUnion, local[2], local[3]);
        if (pin.lastLayer() > pin.firstLayer()) {
          part.through = true;
        }
        if (part.movable) {
          // Half of the copper clearance is a cheap first margin. RfPlacementRoom checks the
          // exact clearance of each pair of pads.
          double half = copperClearance(pin) / 2.0;
          extend(part.local, local[0] - half, local[1] - half);
          extend(part.local, local[2] + half, local[3] + half);
        }
      }
    }
    if (part.local[0] > part.local[2]) {
      part.local = new double[] {-0.25, -0.25, 0.25, 0.25};
      world =
          new double[] {
            part.startX - 0.25, part.startY - 0.25, part.startX + 0.25, part.startY + 0.25
          };
    }
    part.area = (part.local[2] - part.local[0]) * (part.local[3] - part.local[1]);
    if (part.can) {
      part.localInner = canInner(part, padUnion);
    }
    int count = rotations.length;
    part.boxes = new double[count][];
    part.innerBoxes = new double[count][];
    part.padX = new double[count][part.pads.size()];
    part.padY = new double[count][part.pads.size()];
    for (int r = 0; r < count; r++) {
      double angle = Math.toRadians(part.mirror * rotations[r]);
      double cos = StrictMath.cos(angle);
      double sin = StrictMath.sin(angle);
      part.boxes[r] = rotateBox(part.local, cos, sin);
      if (part.localInner != null) {
        part.innerBoxes[r] = rotateBox(part.localInner, cos, sin);
      }
      for (Pad pad : part.pads) {
        part.padX[r][pad.index] = snap(pad.posX * cos - pad.posY * sin);
        part.padY[r][pad.index] = snap(pad.posX * sin + pad.posY * cos);
      }
    }
    part.posX = part.startX;
    part.posY = part.startY;
    part.rot = rotationIndex(part.startRot);
    if (part.movable) {
      setPose(part, part.startX, part.startY, part.rot);
      return;
    }
    // A fixed part keeps its exact start pose, also at an angle off the rotation step.
    part.fixedBoxes = new ArrayList<>();
    double[] fixed = emptyBox();
    for (double[][] polygon : polygons) {
      for (double[] slab : slabs(polygon)) {
        part.fixedBoxes.add(slab);
        extend(fixed, slab[0], slab[1]);
        extend(fixed, slab[2], slab[3]);
      }
    }
    if (polygons.isEmpty()) {
      fixed = world;
      part.fixedBoxes.add(world);
    }
    System.arraycopy(fixed, 0, part.box, 0, 4);
    part.padX = new double[1][part.pads.size()];
    part.padY = new double[1][part.pads.size()];
    for (Pad pad : part.pads) {
      Pin pin = (Pin) job.board.getItem(pad.id);
      FloatPoint centre = pin.getCenter().toFloat();
      part.padX[0][pad.index] = snap(centre.x / scale - part.startX);
      part.padY[0][pad.index] = snap(centre.y / scale - part.startY);
    }
    part.rot = 0;
    if (part.can) {
      double angle = Math.toRadians(part.mirror * part.startRot);
      part.innerBoxes =
          new double[][] {rotateBox(part.localInner, StrictMath.cos(angle), StrictMath.sin(angle))};
    }
    part.active = touchesBoard(fixed);
    part.placed = part.active;
  }

  /** DSN export writes a non-plated hole as keepouts, the live plugin as a pad. */
  private static boolean isHole(Item item) {
    if (item instanceof Pin pin) {
      return pin.getPadstack() != null && pin.getPadstack().holeOnly;
    }
    return item.getClass() == ObstacleArea.class && item.netCount() == 0;
  }

  private double copperClearance(Pin pin) {
    if (job.board.rules == null || job.board.rules.clearanceMatrix == null) {
      return 0.0;
    }
    int layer = Math.max(0, pin.firstLayer());
    int value =
        job.board.rules.clearanceMatrix.getValue(pin.clearanceClassIndex(), 1, layer, false);
    for (int i = 0; i < pin.netCount(); i++) {
      Net net = job.board.rules.nets.get(pin.getNetNumber(i));
      if (net != null && net.getNetClass() != null) {
        value =
            Math.max(
                value,
                job.board.rules.clearanceMatrix.getValue(
                    net.getNetClass().getTraceClearanceClass(), 1, layer, false));
      }
    }
    return Math.min(MAX_COPPER_CLEARANCE_MM, value / scale);
  }

  /** Splits an orthogonal concave courtyard into horizontal slabs, else returns its box. */
  private static List<double[]> slabs(double[][] polygon) {
    double[] box = emptyBox();
    double area = 0.0;
    boolean orthogonal = true;
    for (int i = 0; i < polygon.length; i++) {
      double[] a = polygon[i];
      double[] b = polygon[(i + 1) % polygon.length];
      extend(box, a[0], a[1]);
      area += a[0] * b[1] - b[0] * a[1];
      if (Math.abs(a[0] - b[0]) > 1.0e-3 && Math.abs(a[1] - b[1]) > 1.0e-3) {
        orthogonal = false;
      }
    }
    List<double[]> result = new ArrayList<>();
    double boxArea = (box[2] - box[0]) * (box[3] - box[1]);
    if (!orthogonal || Math.abs(area) / 2.0 > 0.9 * boxArea) {
      result.add(box);
      return result;
    }
    double[] levels = Arrays.stream(polygon).mapToDouble(p -> p[1]).sorted().distinct().toArray();
    for (int i = 0; i + 1 < levels.length; i++) {
      if (levels[i + 1] - levels[i] < 1.0e-3) {
        continue;
      }
      double mid = (levels[i] + levels[i + 1]) / 2.0;
      List<Double> cuts = new ArrayList<>();
      for (int k = 0; k < polygon.length; k++) {
        double[] a = polygon[k];
        double[] b = polygon[(k + 1) % polygon.length];
        if ((a[1] > mid) != (b[1] > mid)) {
          cuts.add(a[0]);
        }
      }
      cuts.sort(Double::compare);
      for (int k = 0; k + 1 < cuts.size(); k += 2) {
        result.add(new double[] {cuts.get(k), levels[i], cuts.get(k + 1), levels[i + 1]});
      }
    }
    return result;
  }

  /** Inner area of a can: inside the wall pads, and at least a fixed inset from the outline. */
  private static double[] canInner(Part part, double[] padUnion) {
    double[] inner = {
      part.local[0] + CAN_MIN_INSET_MM,
      part.local[1] + CAN_MIN_INSET_MM,
      part.local[2] - CAN_MIN_INSET_MM,
      part.local[3] - CAN_MIN_INSET_MM
    };
    if (part.pads.isEmpty()) {
      return inner;
    }
    double width = padUnion[2] - padUnion[0];
    double height = padUnion[3] - padUnion[1];
    for (Pad pad : part.pads) {
      double[] b = pad.box;
      double left = b[0] - padUnion[0];
      double right = padUnion[2] - b[2];
      double bottom = b[1] - padUnion[1];
      double top = padUnion[3] - b[3];
      double padWidth = b[2] - b[0];
      double padHeight = b[3] - b[1];
      if (padWidth < width / 4.0) {
        if (left < width / 4.0) {
          inner[0] = Math.max(inner[0], b[2] + CAN_PAD_MARGIN_MM);
        }
        if (right < width / 4.0) {
          inner[2] = Math.min(inner[2], b[0] - CAN_PAD_MARGIN_MM);
        }
      }
      if (padHeight < height / 4.0) {
        if (bottom < height / 4.0) {
          inner[1] = Math.max(inner[1], b[3] + CAN_PAD_MARGIN_MM);
        }
        if (top < height / 4.0) {
          inner[3] = Math.min(inner[3], b[1] - CAN_PAD_MARGIN_MM);
        }
      }
    }
    return inner;
  }

  static double[] rotateBox(double[] box, double cos, double sin) {
    double[] result = emptyBox();
    for (int i = 0; i < 4; i++) {
      double x = box[(i & 1) * 2];
      double y = box[1 + (i >> 1) * 2];
      extend(result, snap(x * cos - y * sin), snap(x * sin + y * cos));
    }
    return result;
  }

  private void readNets() {
    roles = new RfPlacementNets(this);
    Map<String, NetLink> byNumber = new TreeMap<>();
    Map<NetLink, Net> source = new HashMap<>();
    for (Part part : parts) {
      if (part.can) {
        continue;
      }
      for (Pad pad : part.pads) {
        Pin pin = (Pin) job.board.getItem(pad.id);
        if (pin.netCount() == 0) {
          continue;
        }
        Net net = job.board.rules.nets.get(pin.getNetNumber(0));
        if (net == null) {
          continue;
        }
        NetLink link =
            byNumber.computeIfAbsent(
                net.name + "\u0000" + net.subnetNumber,
                _ -> {
                  NetLink created = new NetLink();
                  created.number = net.netNumber;
                  created.name = net.name == null ? "" : net.name.toUpperCase(Locale.ROOT);
                  source.put(created, net);
                  return created;
                });
        link.pads.add(pad);
        pad.net = link;
        if (!link.parts.contains(part)) {
          link.parts.add(part);
        }
      }
    }
    roles.classify(new ArrayList<>(byNumber.values()), source);
    List<String> supplies = new ArrayList<>();
    int rfCount = 0;
    for (NetLink link : byNumber.values()) {
      if (link.supply && link.parts.size() > 1) {
        supplies.add(source.get(link).name);
      }
      if (link.rf && link.parts.size() > 1) {
        rfCount++;
      }
    }
    job.logInfo(
        "Placement nets: "
            + rfCount
            + " RF, "
            + supplies.size()
            + " supply"
            + (supplies.isEmpty() ? "." : " (" + String.join(", ", supplies) + ")."));
    for (NetLink link : byNumber.values()) {
      boolean carried = link.plane && link.supply;
      if (link.ground || carried || link.parts.size() < 2) {
        for (Pad pad : link.pads) {
          pad.net = null;
          pad.ground = link.ground;
          pad.planeRail = carried ? link : null;
        }
        continue;
      }
      link.weight = link.rf ? rfWeight : link.supply ? supplyWeight : 1.0;
      nets.add(link);
      for (Part part : link.parts) {
        part.nets.add(link);
      }
    }
    for (Part part : parts) {
      Set<Part> others = new HashSet<>();
      for (NetLink link : part.nets) {
        others.addAll(link.parts);
      }
      part.connections = Math.max(0, others.size() - 1);
    }
  }

  Part partOf(Component component) {
    for (Part part : parts) {
      if (part.component == component) {
        return part;
      }
    }
    return null;
  }

  int rotationIndex(double degrees) {
    double snapped = RfPlacementGeometry.snapRotationDegrees(degrees, step);
    return (int) Math.min(rotations.length - 1, Math.round(snapped / step));
  }

  void setPose(Part part, double x, double y, int rot) {
    part.posX = x;
    part.posY = y;
    part.rot = rot;
    double[] local = part.boxes[rot];
    part.box[0] = x + local[0];
    part.box[1] = y + local[1];
    part.box[2] = x + local[2];
    part.box[3] = y + local[3];
  }

  /** Sets the pose so that the centre of the part box lies on the given point. */
  void setCentre(Part part, double x, double y, int rot) {
    double[] local = part.boxes[rot];
    setPose(part, x - (local[0] + local[2]) / 2.0, y - (local[1] + local[3]) / 2.0, rot);
  }

  double[] innerOf(Part can) {
    double[] local = can.innerBoxes[can.rot];
    return new double[] {
      can.posX + local[0], can.posY + local[1], can.posX + local[2], can.posY + local[3]
    };
  }

  boolean touchesBoard(double[] box) {
    if (!overlaps(box, bounds, 0.0)) {
      return false;
    }
    return contains((box[0] + box[2]) / 2.0, (box[1] + box[3]) / 2.0)
        || contains(box[0], box[1])
        || contains(box[2], box[1])
        || contains(box[0], box[3])
        || contains(box[2], box[3])
        || crossesOutline(box, 0.0);
  }

  boolean contains(double x, double y) {
    if (rectangular) {
      return x >= bounds[0] && x <= bounds[2] && y >= bounds[1] && y <= bounds[3];
    }
    for (double[][] polygon : outline) {
      boolean inside = false;
      for (int i = 0, j = polygon.length - 1; i < polygon.length; j = i++) {
        double[] a = polygon[i];
        double[] b = polygon[j];
        if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) {
          inside = !inside;
        }
      }
      if (inside) {
        return true;
      }
    }
    return false;
  }

  private boolean crossesOutline(double[] box, double margin) {
    double left = box[0] - margin;
    double bottom = box[1] - margin;
    double right = box[2] + margin;
    double top = box[3] + margin;
    for (double[][] polygon : outline) {
      for (int i = 0, j = polygon.length - 1; i < polygon.length; j = i++) {
        if (segmentHitsBox(polygon[j], polygon[i], left, bottom, right, top)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean segmentHitsBox(
      double[] a, double[] b, double left, double bottom, double right, double top) {
    double dx = b[0] - a[0];
    double dy = b[1] - a[1];
    double enter = 0.0;
    double leave = 1.0;
    for (int side = 0; side < 4; side++) {
      double p = side == 0 ? -dx : side == 1 ? dx : side == 2 ? -dy : dy;
      double q =
          side == 0
              ? a[0] - left
              : side == 1 ? right - a[0] : side == 2 ? a[1] - bottom : top - a[1];
      if (p == 0.0) {
        if (q <= 0.0) {
          return false;
        }
        continue;
      }
      double t = q / p;
      if (p < 0.0) {
        enter = Math.max(enter, t);
      } else {
        leave = Math.min(leave, t);
      }
      if (enter >= leave) {
        return false;
      }
    }
    return true;
  }

  boolean insideBoard(double[] box) {
    if (box[0] - clearance < bounds[0]
        || box[1] - clearance < bounds[1]
        || box[2] + clearance > bounds[2]
        || box[3] + clearance > bounds[3]) {
      return false;
    }
    return rectangular
        || (contains((box[0] + box[2]) / 2.0, (box[1] + box[3]) / 2.0)
            && !crossesOutline(box, Math.max(clearance, 1.0e-6)));
  }

  /** Whether the current pose of {@code part} is legal against every active part. */
  boolean legal(Part part) {
    double[] box = part.box;
    if (part.host != null) {
      double[] inner = part.host.innerBoxes[part.host.rot];
      if (box[0] < part.host.posX + inner[0]
          || box[1] < part.host.posY + inner[1]
          || box[2] > part.host.posX + inner[2]
          || box[3] > part.host.posY + inner[3]) {
        return false;
      }
    }
    for (Part other : parts) {
      if (!other.active || other == part || other == part.host) {
        continue;
      }
      if (!room.near(part, other)) {
        continue;
      }
      if (!room.clear(part, other)) {
        return false;
      }
      if (other.front != part.front && !other.through && !part.through) {
        continue;
      }
      double gap = room.gap(part, other, GAP_MM);
      if (!overlaps(box, other.box, gap)) {
        continue;
      }
      if (other.fixedBoxes == null || other.fixedBoxes.size() == 1) {
        return false;
      }
      for (double[] slab : other.fixedBoxes) {
        if (overlaps(box, slab, gap)) {
          return false;
        }
      }
    }
    for (double[] obstacle : obstacles) {
      if (overlaps(box, obstacle, GAP_MM)) {
        return false;
      }
    }
    return insideBoard(box) && room.viasInside(part);
  }

  static boolean overlaps(double[] a, double[] b, double gap) {
    return a[0] < b[2] + gap && a[2] + gap > b[0] && a[1] < b[3] + gap && a[3] + gap > b[1];
  }

  /**
   * Moves the centre of {@code part} to the legal place nearest to the target, searching the whole
   * allowed area. Leaves the pose unchanged and returns false when there is none.
   */
  boolean placeNearest(Part part, double x, double y, int[] choices) {
    return placeNearest(part, x, y, choices, Double.POSITIVE_INFINITY);
  }

  boolean placeNearest(Part part, double x, double y, int[] choices, double limit) {
    final double oldX = part.posX;
    final double oldY = part.posY;
    final int oldRot = part.rot;
    double[] area = part.host != null ? innerOf(part.host) : bounds;
    double targetX = Math.max(area[0], Math.min(area[2], x));
    double targetY = Math.max(area[1], Math.min(area[3], y));
    for (int rot : choices) {
      setCentre(part, targetX, targetY, rot);
      if (legal(part)) {
        return true;
      }
    }
    if (fineOffsets == null) {
      fineOffsets = offsets(FINE_GRID_MM, 0.0, FINE_RANGE_MM);
      double range = Math.hypot(bounds[2] - bounds[0], bounds[3] - bounds[1]);
      coarseOffsets = offsets(Math.max(GRID_MM, range / 400.0), FINE_RANGE_MM, range);
    }
    double reach =
        Math.min(
            limit,
            Math.hypot(
                Math.max(targetX - area[0], area[2] - targetX),
                Math.max(targetY - area[1], area[3] - targetY)));
    for (double[][] table : new double[][][] {fineOffsets, coarseOffsets}) {
      for (double[] offset : table) {
        if (offset[2] > reach) {
          break;
        }
        double cx = targetX + offset[0];
        double cy = targetY + offset[1];
        if (cx < area[0] || cx > area[2] || cy < area[1] || cy > area[3]) {
          continue;
        }
        for (int rot : choices) {
          setCentre(part, cx, cy, rot);
          if (legal(part)) {
            return true;
          }
        }
      }
    }
    setPose(part, oldX, oldY, oldRot);
    return false;
  }

  private static double[][] offsets(double grid, double from, double to) {
    int n = (int) Math.ceil(to / grid);
    List<double[]> list = new ArrayList<>();
    for (int i = -n; i <= n; i++) {
      for (int j = -n; j <= n; j++) {
        double d = Math.hypot(i * grid, j * grid);
        if (d > from && d <= to) {
          list.add(new double[] {i * grid, j * grid, d});
        }
      }
    }
    list.sort(Comparator.comparingDouble(o -> o[2]));
    return list.toArray(new double[0][]);
  }

  /** Every allowed rotation, starting with {@code first}. */
  int[] choicesFrom(int first) {
    int[] result = new int[rotations.length];
    for (int i = 0; i < result.length; i++) {
      result[i] = (first + i) % result.length;
    }
    return result;
  }

  /** Shortest-tree length over the pads of placed parts. */
  double netLength(NetLink link) {
    int n = 0;
    double[] xs = new double[link.pads.size()];
    double[] ys = new double[link.pads.size()];
    for (Pad pad : link.pads) {
      if (pad.part.placed) {
        xs[n] = pad.part.padAtX(pad);
        ys[n] = pad.part.padAtY(pad);
        n++;
      }
    }
    if (n < 2) {
      return 0.0;
    }
    if (n == 2) {
      return Math.hypot(xs[0] - xs[1], ys[0] - ys[1]);
    }
    if (n > 24) {
      double[] box = emptyBox();
      for (int i = 0; i < n; i++) {
        extend(box, xs[i], ys[i]);
      }
      return (box[2] - box[0]) + (box[3] - box[1]);
    }
    double[] best = new double[n];
    boolean[] used = new boolean[n];
    used[0] = true;
    for (int i = 1; i < n; i++) {
      best[i] = Math.hypot(xs[0] - xs[i], ys[0] - ys[i]);
    }
    double total = 0.0;
    for (int k = 1; k < n; k++) {
      int next = -1;
      for (int i = 1; i < n; i++) {
        if (!used[i] && (next < 0 || best[i] < best[next])) {
          next = i;
        }
      }
      used[next] = true;
      total += best[next];
      for (int i = 1; i < n; i++) {
        if (!used[i]) {
          best[i] = Math.min(best[i], Math.hypot(xs[next] - xs[i], ys[next] - ys[i]));
        }
      }
    }
    return total;
  }

  void addTerm(Term term) {
    terms.add(term);
    for (Part part : term.parts) {
      if (!part.terms.contains(term)) {
        part.terms.add(term);
      }
    }
  }

  /** Recomputes and caches every cost. */
  double totalCost() {
    room.refresh();
    double total = 0.0;
    for (NetLink link : nets) {
      link.cost = link.weight * netLength(link);
      total += link.cost;
    }
    for (Term term : terms) {
      term.cost = term.compute();
      total += term.cost;
    }
    return total;
  }

  /** Cost of everything that touches {@code part}, without caching. */
  double localCost(Part part) {
    double total = 0.0;
    for (NetLink link : part.nets) {
      total += link.weight * netLength(link);
    }
    for (Term term : part.terms) {
      total += term.compute();
    }
    return total;
  }

  double cachedLocalCost(Part part) {
    double total = 0.0;
    for (NetLink link : part.nets) {
      total += link.cost;
    }
    for (Term term : part.terms) {
      total += term.cost;
    }
    return total;
  }

  void commitLocalCost(Part part) {
    for (NetLink link : part.nets) {
      link.cost = link.weight * netLength(link);
    }
    for (Term term : part.terms) {
      term.cost = term.compute();
    }
  }

  State save() {
    int n = parts.size();
    State state =
        new State(
            new double[n],
            new double[n],
            new int[n],
            new boolean[n],
            new boolean[n],
            new Part[n],
            new boolean[n]);
    for (Part part : parts) {
      state.posX[part.index] = part.posX;
      state.posY[part.index] = part.posY;
      state.rot[part.index] = part.rot;
      state.active[part.index] = part.active;
      state.placed[part.index] = part.placed;
      state.host[part.index] = part.host;
      state.squeezed[part.index] = part.squeezed;
    }
    return state;
  }

  void restore(State state) {
    for (Part part : parts) {
      if (part.movable) {
        setPose(part, state.posX[part.index], state.posY[part.index], state.rot[part.index]);
        part.active = state.active[part.index];
        part.placed = state.placed[part.index];
        part.host = state.host[part.index];
        part.squeezed = state.squeezed[part.index];
      }
    }
  }

  /** Leaves a movable part at its start pose. */
  void park(Part part) {
    setPose(part, part.startX, part.startY, rotationIndex(part.startRot));
    part.placed = false;
    part.squeezed = false;
    part.host = null;
    part.active = touchesBoard(part.box);
  }

  /** Writes every placed movable part to the board. */
  void apply() {
    applyTo(job.board);
  }

  /** Writes every placed movable part to the board or to an untouched copy of it. */
  void applyTo(RoutingBoard board) {
    for (Part part : parts) {
      if (part.movable && part.placed) {
        RfLayoutPlacement.moveWithoutOutlineUpdate(
            board,
            board.components.get(part.component.id),
            part.posX * scale,
            part.posY * scale,
            part.mirror * (rotations[part.rot] - part.startRot));
      }
    }
    board.invalidateEdgePinNetCache();
  }

  static double[] emptyBox() {
    return new double[] {
      Double.POSITIVE_INFINITY,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
      Double.NEGATIVE_INFINITY
    };
  }

  static void extend(double[] box, double x, double y) {
    box[0] = Math.min(box[0], x);
    box[1] = Math.min(box[1], y);
    box[2] = Math.max(box[2], x);
    box[3] = Math.max(box[3], y);
  }
}
