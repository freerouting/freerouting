package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.RfPlacementModel.Term;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Copper clearance and routing room between parts of the placement model. Pads of different nets on
 * two parts always keep the clearance the board rules give that pair. When the spacing factor is
 * above zero, parts also keep room for traces, ICs and connectors keep escape room, pads on a plane
 * net keep a place for a via, and crowding on a coarse grid adds to the cost.
 */
final class RfPlacementRoom {

  // Upper end of router.rf.layout_spacing. Beyond it few parts still fit with their room.
  static final double MAX_FACTOR = 4.0;
  // Share of one board side that parts and their room may fill before the room is reduced.
  // Above about half, irregular shapes no longer pack without long detours.
  private static final double MAX_FILL = 0.55;
  private static final double MIN_FIT = 0.25;
  // Caps the pad clearance used for placement, so that high-voltage rules do not block it.
  private static final double MAX_CLEARANCE_MM = 2.0;
  // Covers rounding of coordinates.
  private static final double SAFETY_MM = 0.01;
  // Gap between a pad and its reserved via, about one common clearance.
  private static final double VIA_STUB_MM = 0.15;
  // Pads of one net this close can share a via, as neighbouring pins of one IC do.
  private static final double SHARE_MM = 1.5;
  // Share of the room kept between parts that belong together, such as a capacitor and its IC.
  private static final double CLOSE_SHARE = 0.4;
  // Limit of escape room at factor 1, enough for several traces to leave a dense package.
  private static final double MAX_ESCAPE_MM = 3.0;
  // Cell of the crowding grid, about the size of a small group of parts.
  private static final double CELL_MM = 6.0;
  // Crowding cost relative to millimetres of connection length.
  private static final double CROWD_WEIGHT = 1.5;
  // Cost of a part placed without its room, worth a few millimetres of detour.
  private static final double SQUEEZED_COST = 5.0;
  // Crowding learned from a missing connection: most at its ends, less along the way, capped.
  private static final double LEARNED_END = 0.6;
  private static final double LEARNED_PATH = 0.15;
  private static final double LEARNED_MAX = 3.0;
  private static final double[][] DIRECTIONS = {
    {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
  };

  private final RfPlacementModel model;
  private final double[][] matrix;
  private final double maxClearance;
  final double factor;
  private final double channel;
  private final Set<Long> close = new HashSet<>();
  private final Map<Integer, Set<Integer>> planeLayers = new HashMap<>();
  private int vias;
  private int shared;
  private int missing;
  boolean relaxed;

  private double cell;
  private int columns;
  private int rows;
  private double[] load;
  private double limit;
  // Extra crowding learned from missing connections of a short routing pass.
  private double[] learned;
  private boolean steering;

  /** Copper of one part: pads first, then reserved vias and their stubs. */
  static final class Copper {
    int count;
    int pads;
    int[] net;
    int[] cls;
    int[] from;
    int[] to;
    double[][][] boxes;
    double[][] unions;
  }

  RfPlacementRoom(RfPlacementModel model) {
    this.model = model;
    Double configured = model.job.routerSettings.rf.layoutSpacing;
    double wanted =
        configured == null || configured.isNaN()
            ? 0.0
            : Math.max(0.0, Math.min(MAX_FACTOR, configured));
    BoardRules rules = model.job.board.rules;
    int classes =
        rules == null || rules.clearanceMatrix == null ? 0 : rules.clearanceMatrix.getClassCount();
    matrix = new double[classes][classes];
    double largest = 0.0;
    int layers = model.job.board.getLayerCount();
    for (int i = 0; i < classes; i++) {
      for (int j = 0; j < classes; j++) {
        int value = 0;
        for (int layer = 0; layer < layers; layer++) {
          value = Math.max(value, rules.clearanceMatrix.getValue(i, j, layer, false));
        }
        matrix[i][j] = Math.min(MAX_CLEARANCE_MM, value / model.scale);
        largest = Math.max(largest, matrix[i][j]);
      }
    }
    maxClearance = largest;
    for (ConductionArea area : model.job.board.getConductionAreas()) {
      for (int i = 0; i < area.netCount(); i++) {
        Net net = rules.nets.get(area.getNetNumber(i));
        if (net != null && net.containsPlane() && model.roles.planeOn(net, area.getLayer())) {
          planeLayers.computeIfAbsent(net.netNumber, _ -> new HashSet<>()).add(area.getLayer());
        }
      }
    }
    NetClass base = classes == 0 ? null : rules.getDefaultNetClass();
    channel = base == null ? 0.4 : channelOf(base);
    this.factor = fitted(wanted);
    for (Part part : model.parts) {
      build(part);
    }
  }

  /**
   * Reduces the routing room on a dense board. When the parts and their room would fill more of one
   * side than can be packed, the room shrinks until they fit, down to a quarter of the wish.
   */
  private double fitted(double wanted) {
    if (wanted <= 0.0 || matrix.length == 0) {
      return wanted;
    }
    double board = 0.0;
    for (double[][] polygon : model.outline) {
      double area = 0.0;
      for (int i = 0; i < polygon.length; i++) {
        double[] a = polygon[i];
        double[] b = polygon[(i + 1) % polygon.length];
        area += a[0] * b[1] - b[0] * a[1];
      }
      board += Math.abs(area) / 2.0;
    }
    for (Part part : model.parts) {
      if (!part.can) {
        measureRoom(part, 1.0);
      }
    }
    double result = wanted;
    for (int i = 0; i < 12 && result > wanted * MIN_FIT; i++) {
      if (fill(result) <= MAX_FILL * board) {
        break;
      }
      result = Math.max(wanted * MIN_FIT, result * 0.85);
    }
    for (Part part : model.parts) {
      part.room = 0.0;
      part.demand = 0.0;
    }
    if (result < wanted) {
      model.job.logInfo(
          String.format(
              Locale.ROOT,
              "The board is dense. Routing room factor %.2f was reduced to %.2f.",
              wanted,
              result));
    }
    return result;
  }

  private double fill(double scale) {
    double front = 0.0;
    double back = 0.0;
    for (Part part : model.parts) {
      if (part.can || (!part.movable && !part.placed)) {
        continue;
      }
      double area;
      if (part.movable) {
        double extra = part.room * scale;
        area = (part.local[2] - part.local[0] + extra) * (part.local[3] - part.local[1] + extra);
      } else {
        double[] b = model.bounds;
        area =
            Math.max(0.0, Math.min(b[2], part.box[2]) - Math.max(b[0], part.box[0]))
                * Math.max(0.0, Math.min(b[3], part.box[3]) - Math.max(b[1], part.box[1]));
      }
      if (part.front || part.through) {
        front += area;
      }
      if (!part.front || part.through) {
        back += area;
      }
    }
    return Math.max(front, back);
  }

  private double clearance(int a, int b) {
    if (a < 0 || b < 0 || a >= matrix.length || b >= matrix.length) {
      return 0.0;
    }
    return matrix[a][b];
  }

  private double width(NetClass netClass) {
    int half = 0;
    for (int layer = 0; layer < netClass.layerCount(); layer++) {
      half = Math.max(half, netClass.getTraceHalfWidth(layer));
    }
    return 2.0 * half / model.scale;
  }

  private double channelOf(NetClass netClass) {
    int cls = netClass.getTraceClearanceClass();
    return Math.max(0.1, width(netClass) + clearance(cls, 1));
  }

  private Net netOf(Pad pad) {
    Pin pin = (Pin) model.job.board.getItem(pad.id);
    return pin.netCount() == 0 ? null : model.job.board.rules.nets.get(pin.getNetNumber(0));
  }

  private void build(Part part) {
    List<double[]> boxes = new ArrayList<>();
    List<int[]> info = new ArrayList<>();
    for (Pad pad : part.pads) {
      Pin pin = (Pin) model.job.board.getItem(pad.id);
      boxes.add(pad.box);
      info.add(
          new int[] {
            pin.netCount() == 0 ? 0 : pin.getNetNumber(0),
            pin.clearanceClassIndex(),
            pin.firstLayer(),
            pin.lastLayer()
          });
    }
    for (double[] hole : part.holes) {
      boxes.add(Arrays.copyOf(hole, 4));
      info.add(new int[] {0, (int) hole[8], 0, model.job.board.getLayerCount() - 1});
    }
    if (factor > 0.0 && !part.can && matrix.length > 0) {
      reserveVias(part, boxes, info);
      measureRoom(part, factor);
    }
    Copper copper = new Copper();
    copper.count = boxes.size();
    copper.pads = part.pads.size() + part.holes.size();
    copper.net = new int[copper.count];
    copper.cls = new int[copper.count];
    copper.from = new int[copper.count];
    copper.to = new int[copper.count];
    for (int i = 0; i < copper.count; i++) {
      copper.net[i] = info.get(i)[0];
      copper.cls[i] = info.get(i)[1];
      copper.from[i] = info.get(i)[2];
      copper.to[i] = info.get(i)[3];
    }
    int count = part.movable ? model.rotations.length : 1;
    copper.boxes = new double[count][copper.count][];
    copper.unions = new double[count][];
    double reach = part.room;
    for (int r = 0; r < count; r++) {
      double angle =
          Math.toRadians(part.mirror * (part.movable ? model.rotations[r] : part.startRot));
      double cos = StrictMath.cos(angle);
      double sin = StrictMath.sin(angle);
      double[] union = RfPlacementModel.emptyBox();
      for (int i = 0; i < copper.count; i++) {
        double[] box;
        if (!part.movable && i < part.pads.size()) {
          box = part.pads.get(i).startBox;
        } else if (!part.movable && i < copper.pads) {
          box = Arrays.copyOfRange(part.holes.get(i - part.pads.size()), 4, 8);
        } else {
          box = RfPlacementModel.rotateBox(boxes.get(i), cos, sin);
        }
        copper.boxes[r][i] = box;
        RfPlacementModel.extend(union, box[0], box[1]);
        RfPlacementModel.extend(union, box[2], box[3]);
      }
      copper.unions[r] = union;
      if (copper.count > 0) {
        double[] outer = part.movable ? part.boxes[r] : relative(part);
        double out =
            Math.max(
                Math.max(outer[0] - union[0], outer[1] - union[1]),
                Math.max(union[2] - outer[2], union[3] - outer[3]));
        reach = Math.max(reach, Math.max(0.0, out) + maxClearance + SAFETY_MM);
      }
    }
    part.copper = copper;
    part.reach = reach;
  }

  private static double[] relative(Part part) {
    return new double[] {
      part.box[0] - part.posX,
      part.box[1] - part.posY,
      part.box[2] - part.posX,
      part.box[3] - part.posY
    };
  }

  private ViaInfo viaFor(NetClass netClass) {
    if (netClass == null || netClass.areViasForbidden()) {
      return null;
    }
    ViaRule rule = netClass.getViaRule();
    if (rule == null || rule.viaCount() == 0) {
      rule = model.job.board.rules.getDefaultViaRule();
    }
    return rule == null || rule.viaCount() == 0 ? null : rule.getVia(0);
  }

  /**
   * Reserves a via and a short stub beside every surface pad whose plane lies on another layer.
   * Pads of the same part and net that sit close together share one via.
   */
  private void reserveVias(Part part, List<double[]> boxes, List<int[]> info) {
    RoutingBoard board = model.job.board;
    if (planeLayers.isEmpty() || board.getLayerCount() < 2) {
      return;
    }
    double cx = (part.local[0] + part.local[2]) / 2.0;
    double cy = (part.local[1] + part.local[3]) / 2.0;
    for (Pad pad : part.pads) {
      int[] own = info.get(pad.index);
      Set<Integer> planes = planeLayers.get(own[0]);
      if (planes == null || own[2] != own[3] || planes.contains(own[2])) {
        continue;
      }
      if (servedNearby(pad, own[0], boxes, info)) {
        shared++;
        continue;
      }
      NetClass netClass = netOf(pad).getNetClass();
      ViaInfo via = viaFor(netClass);
      if (via == null || via.getPadstack() == null) {
        continue;
      }
      int from = via.getPadstack().fromLayer();
      int to = via.getPadstack().toLayer();
      ConvexShape shape = via.getPadstack().getShape(Math.max(from, Math.min(to, own[2])));
      if (shape == null) {
        continue;
      }
      double radius = shape.maxWidth() / 2.0 / model.scale;
      double stub = Math.min(radius, width(netClass) / 2.0);
      double[][] best = null;
      double bestScore = Double.NEGATIVE_INFINITY;
      double halfX = (pad.box[2] - pad.box[0]) / 2.0;
      double halfY = (pad.box[3] - pad.box[1]) / 2.0;
      double ox = pad.posX - cx;
      double oy = pad.posY - cy;
      double length = Math.max(1.0e-6, Math.hypot(ox, oy));
      for (double extra : new double[] {0.0, 0.4, 0.8}) {
        for (double[] dir : DIRECTIONS) {
          double norm = Math.hypot(dir[0], dir[1]);
          double ux = dir[0] / norm;
          double uy = dir[1] / norm;
          double edge =
              Math.min(
                  ux == 0.0 ? Double.MAX_VALUE : halfX / Math.abs(ux),
                  uy == 0.0 ? Double.MAX_VALUE : halfY / Math.abs(uy));
          double d = edge + radius + VIA_STUB_MM + extra;
          double vx = pad.posX + ux * d;
          double vy = pad.posY + uy * d;
          double[] viaBox = {vx - radius, vy - radius, vx + radius, vy + radius};
          double[] stubBox = {
            Math.min(pad.posX, vx) - stub,
            Math.min(pad.posY, vy) - stub,
            Math.max(pad.posX, vx) + stub,
            Math.max(pad.posY, vy) + stub
          };
          if (!clearOfOwn(boxes, info, own[0], viaBox, via.getClearanceClassIndex(), from, to)
              || !clearOfOwn(
                  boxes,
                  info,
                  own[0],
                  stubBox,
                  netClass.getTraceClearanceClass(),
                  own[2],
                  own[3])) {
            continue;
          }
          double score = (ux * ox + uy * oy) / length;
          if (score > bestScore + 1.0e-9) {
            bestScore = score;
            best = new double[][] {viaBox, stubBox};
          }
        }
        if (best != null) {
          break;
        }
      }
      if (best == null) {
        missing++;
        continue;
      }
      vias++;
      boxes.add(best[0]);
      info.add(new int[] {own[0], via.getClearanceClassIndex(), from, to});
      boxes.add(best[1]);
      info.add(new int[] {own[0], netClass.getTraceClearanceClass(), own[2], own[3]});
    }
  }

  private static boolean servedNearby(Pad pad, int net, List<double[]> boxes, List<int[]> info) {
    for (int i = 0; i < boxes.size(); i++) {
      int[] other = info.get(i);
      if (other[0] == net && other[3] > other[2] && distance(pad.box, boxes.get(i)) < SHARE_MM) {
        return true;
      }
    }
    return false;
  }

  private boolean clearOfOwn(
      List<double[]> boxes, List<int[]> info, int net, double[] box, int cls, int from, int to) {
    for (int i = 0; i < boxes.size(); i++) {
      int[] other = info.get(i);
      if (other[0] == net || other[2] > to || other[3] < from) {
        continue;
      }
      if (distance(box, boxes.get(i)) < clearance(cls, other[1]) + SAFETY_MM) {
        return false;
      }
    }
    return true;
  }

  static double distance(double[] a, double[] b) {
    double dx = Math.max(0.0, Math.max(a[0] - b[2], b[0] - a[2]));
    double dy = Math.max(0.0, Math.max(a[1] - b[3], b[1] - a[3]));
    return dx == 0.0 ? dy : dy == 0.0 ? dx : Math.hypot(dx, dy);
  }

  /**
   * Room one part keeps around itself. Ordinary parts keep half a trace channel of the default
   * class, so two neighbours leave room for one trace. ICs and connectors keep escape room that
   * grows with the number of connected pads per side.
   */
  private void measureRoom(Part part, double factor) {
    int connected = 0;
    double widest = channel;
    double demand = 0.0;
    for (Pad pad : part.pads) {
      if (pad.net != null) {
        connected++;
        NetClass netClass = netOf(pad).getNetClass();
        double own = netClass == null ? channel : Math.max(channel, channelOf(netClass));
        widest = Math.max(widest, Math.min(own, 3.0 * channel));
        demand += own;
      }
    }
    if (connected == 0) {
      return;
    }
    boolean escapes =
        ("ic".equals(part.kind) || "connector".equals(part.kind)) && part.pads.size() >= 5;
    double room;
    if (escapes) {
      double perSide = connected / 4.0;
      room = Math.min(MAX_ESCAPE_MM, channel * (1.5 + Math.sqrt(perSide)));
    } else {
      // Wide traces need a wider channel between neighbours.
      room = (channel + widest) * 0.25;
    }
    part.room = factor * room;
    part.demand = demand;
  }

  /** Marks two parts that should stay close, such as a decoupling capacitor and its IC. */
  void keepClose(Part a, Part b) {
    close.add(key(a, b));
  }

  private static long key(Part a, Part b) {
    return ((long) Math.min(a.index, b.index) << 32) | Math.max(a.index, b.index);
  }

  void finish() {
    for (NetLink link : model.nets) {
      if (!link.rf || link.parts.size() > 8) {
        continue;
      }
      for (int i = 0; i < link.parts.size(); i++) {
        for (int j = i + 1; j < link.parts.size(); j++) {
          keepClose(link.parts.get(i), link.parts.get(j));
        }
      }
    }
    if (factor <= 0.0) {
      return;
    }
    double[] b = model.bounds;
    cell = Math.max(CELL_MM, Math.max(b[2] - b[0], b[3] - b[1]) / 100.0);
    columns = (int) Math.ceil((b[2] - b[0]) / cell) + 1;
    rows = (int) Math.ceil((b[3] - b[1]) / cell) + 1;
    load = new double[columns * rows];
    learned = new double[columns * rows];
    // Share of a cell that may be filled for free. More routing room lowers it.
    limit = Math.max(0.2, 0.6 - 0.2 * factor);
    for (Part part : model.parts) {
      if (part.movable && !part.can && part.demand > 0.0) {
        Term term =
            new Term() {
              @Override
              double compute() {
                return part.placed ? crowdCost(part) : 0.0;
              }
            };
        term.parts.add(part);
        model.addTerm(term);
      }
    }
    model.job.logInfo(
        String.format(
            Locale.ROOT,
            "Routing room factor %.2f: %d plane via place(s) reserved, %d shared, %d pad(s)"
                + " without a legal via place.",
            factor,
            vias,
            shared,
            missing));
  }

  /** Extra area factor for page sizing: half again as much area per unit of the factor. */
  double spread() {
    return 1.0 + 0.5 * factor;
  }

  double gap(Part a, Part b, double minimum) {
    if (factor <= 0.0 || relaxed || a.can || b.can || a.squeezed || b.squeezed) {
      return minimum;
    }
    double room = a.room + b.room;
    if (room <= minimum) {
      return minimum;
    }
    if (!RfPlacementModel.overlaps(a.box, b.box, room)) {
      return minimum;
    }
    if (close.contains(key(a, b))) {
      room *= CLOSE_SHARE;
    }
    return Math.max(minimum, room);
  }

  /** Whether the copper of two parts keeps the clearance required for each pair of items. */
  boolean clear(Part a, Part b) {
    if (a.can || b.can || (maxClearance <= 0.0 && vias == 0)) {
      return true;
    }
    Copper ca = a.copper;
    Copper cb = b.copper;
    if (ca.count == 0 || cb.count == 0) {
      return true;
    }
    double dx = b.posX - a.posX;
    double dy = b.posY - a.posY;
    double reach = maxClearance + SAFETY_MM;
    double[] ua = ca.unions[a.rot];
    double[] ub = cb.unions[b.rot];
    if (apart(ua, ub, dx, dy, reach)) {
      return true;
    }
    boolean useVias = !relaxed && !a.squeezed && !b.squeezed;
    int na = useVias ? ca.count : ca.pads;
    int nb = useVias ? cb.count : cb.pads;
    double[][] boxA = ca.boxes[a.rot];
    double[][] boxB = cb.boxes[b.rot];
    for (int i = 0; i < na; i++) {
      double[] p = boxA[i];
      if (apart(p, ub, dx, dy, reach)) {
        continue;
      }
      for (int j = 0; j < nb; j++) {
        double[] q = boxB[j];
        // Items of one net may touch. Two reserved vias of one net then share a single via.
        if (ca.net[i] != 0 && ca.net[i] == cb.net[j]) {
          continue;
        }
        if (ca.from[i] > cb.to[j] || cb.from[j] > ca.to[i]) {
          continue;
        }
        double need = clearance(ca.cls[i], cb.cls[j]) + SAFETY_MM;
        if (apart(p, q, dx, dy, need)) {
          continue;
        }
        double gx = Math.max(0.0, Math.max(p[0] - (q[2] + dx), q[0] + dx - p[2]));
        double gy = Math.max(0.0, Math.max(p[1] - (q[3] + dy), q[1] + dy - p[3]));
        if (gx * gx + gy * gy < need * need) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean apart(double[] p, double[] q, double dx, double dy, double gap) {
    return q[0] + dx - p[2] >= gap
        || p[0] - (q[2] + dx) >= gap
        || q[1] + dy - p[3] >= gap
        || p[1] - (q[3] + dy) >= gap;
  }

  boolean near(Part a, Part b) {
    return RfPlacementModel.overlaps(a.box, b.box, Math.max(0.1, a.reach + b.reach));
  }

  /** Whether reserved vias stay inside the board and the host can. */
  boolean viasInside(Part part) {
    Copper copper = part.copper;
    if (relaxed || part.squeezed || copper.count == copper.pads) {
      return true;
    }
    double[] u = copper.unions[part.rot];
    double[] box = {part.posX + u[0], part.posY + u[1], part.posX + u[2], part.posY + u[3]};
    if (part.host != null) {
      double[] inner = model.innerOf(part.host);
      return box[0] >= inner[0] && box[1] >= inner[1] && box[2] <= inner[2] && box[3] <= inner[3];
    }
    for (double[] obstacle : model.obstacles) {
      if (RfPlacementModel.overlaps(box, obstacle, 0.0)) {
        return false;
      }
    }
    return model.insideBoard(box);
  }

  /** Refreshes the crowding grid from the current placement. */
  void refresh() {
    if (load == null) {
      return;
    }
    Arrays.fill(load, 0.0);
    for (Part part : model.parts) {
      if (!part.placed || part.can) {
        continue;
      }
      double share = partLoad(part);
      int c = column(part.centreX());
      int r = row(part.centreY());
      for (int i = -1; i <= 1; i++) {
        for (int j = -1; j <= 1; j++) {
          int x = c + i;
          int y = r + j;
          if (x >= 0 && y >= 0 && x < columns && y < rows) {
            load[y * columns + x] += share * spreadWeight(i, j);
          }
        }
      }
    }
  }

  private static double spreadWeight(int i, int j) {
    return (i == 0 ? 0.5 : 0.25) * (j == 0 ? 0.5 : 0.25);
  }

  private double partLoad(Part part) {
    double area = Math.min(part.area, 4.0 * cell * cell);
    return (area + part.demand * cell * 0.25) / (cell * cell);
  }

  private int column(double x) {
    return Math.max(0, Math.min(columns - 1, (int) ((x - model.bounds[0]) / cell)));
  }

  private int row(double y) {
    return Math.max(0, Math.min(rows - 1, (int) ((y - model.bounds[1]) / cell)));
  }

  private double crowdCost(Part part) {
    int at = row(part.centreY()) * columns + column(part.centreX());
    double size = Math.sqrt(part.area + 1.0);
    double excess = load[at] - limit;
    double cost = excess <= 0.0 ? 0.0 : CROWD_WEIGHT * factor * excess * size * 4.0;
    if (part.squeezed) {
      // A part placed without its routing room and via places.
      cost += SQUEEZED_COST * factor;
    }
    return steering ? cost + learned[at] * size : cost;
  }

  /** Adds crowding along a connection that a short routing pass could not make. */
  void learn(double x0, double y0, double x1, double y1) {
    if (learned == null) {
      return;
    }
    int steps = (int) Math.ceil(Math.hypot(x1 - x0, y1 - y0) / (cell / 2.0)) + 1;
    Set<Integer> seen = new HashSet<>();
    for (int i = 0; i <= steps; i++) {
      double t = i / (double) steps;
      int at = row(y0 + t * (y1 - y0)) * columns + column(x0 + t * (x1 - x0));
      if (seen.add(at)) {
        double weight = i == 0 || i == steps ? LEARNED_END : LEARNED_PATH;
        learned[at] = Math.min(LEARNED_MAX, learned[at] + weight);
      }
    }
  }

  /**
   * Lets learned crowding steer the search. Layouts are compared without it, because the missing
   * connections are then counted directly.
   */
  void steer(boolean on) {
    steering = on;
  }

  /** Crowding learned at a point. */
  double learnedAt(double x, double y) {
    return learned == null ? 0.0 : learned[row(y) * columns + column(x)];
  }
}
