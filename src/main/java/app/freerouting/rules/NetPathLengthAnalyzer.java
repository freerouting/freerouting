package app.freerouting.rules;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Polyline;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Computes deterministic pin-to-pin (xSignal / {@code fromto}) routed copper path lengths across a
 * logical net, including vertical via barrel Z-lengths only when a path changes copper layers.
 *
 * <p>Uses a layer-aware {@code (x, y, layer)} coordinate graph so that:
 *
 * <ul>
 *   <li>Interior contacts (T-junctions, vias, or pins touching the middle of a trace) split the
 *       trace at exact arc-length positions instead of charging the full trace length twice.
 *   <li>Two traces branching through the same via on the same copper layer share one node at zero
 *       via-barrel cost; only cross-layer transitions incur the vertical Z-span.
 * </ul>
 */
public final class NetPathLengthAnalyzer {

  private NetPathLengthAnalyzer() {}

  /** Summary of routed pin-to-pin copper paths on a logical net. */
  public record PinToPinPathSummary(
      int pinCount,
      int connectedPairCount,
      double minPathMm,
      double maxPathMm,
      double totalCopperMm,
      double stubOverheadMm,
      boolean containsConductionArea) {
    /** Backward-compatible constructor without conduction-area flag. */
    public PinToPinPathSummary(
        int pinCount,
        int connectedPairCount,
        double minPathMm,
        double maxPathMm,
        double totalCopperMm,
        double stubOverheadMm) {
      this(
          pinCount, connectedPairCount, minPathMm, maxPathMm, totalCopperMm, stubOverheadMm, false);
    }
  }

  private record CoordNetKey(int x, int y, int netNo) {}

  private record NodeKey(int x, int y, int layer, int netNo) implements Comparable<NodeKey> {
    @Override
    public int compareTo(NodeKey other) {
      int cx = Integer.compare(this.x, other.x);
      if (cx != 0) {
        return cx;
      }
      int cy = Integer.compare(this.y, other.y);
      if (cy != 0) {
        return cy;
      }
      int cl = Integer.compare(this.layer, other.layer);
      return (cl != 0) ? cl : Integer.compare(this.netNo, other.netNo);
    }
  }

  private record Edge(NodeKey to, double weight) {}

  private record QueueEntry(double distance, NodeKey node) implements Comparable<QueueEntry> {
    @Override
    public int compareTo(QueueEntry other) {
      int cmp = Double.compare(this.distance, other.distance);
      return (cmp != 0) ? cmp : this.node.compareTo(other.node);
    }
  }

  private record ContactStop(double arcLen, NodeKey node) {}

  private record CopperGraph(
      Map<NodeKey, List<Edge>> adj,
      List<Pin> pins,
      Map<Pin, List<NodeKey>> pinNodes,
      boolean containsConductionArea) {}

  /**
   * Returns the longest shortest-path routed copper distance between any two pins of the logical
   * net in internal board units (or {@code 0.0} if fewer than two pins are connected).
   */
  public static double maxPinToPinLengthBoardUnits(Net net) {
    PinToPinResult result = analyze(net);
    return result != null ? result.maxBoardUnits() : 0.0;
  }

  /**
   * Returns the shortest routed copper path length between {@code fromPin} and {@code toPin} on the
   * logical net in internal board units, or {@link OptionalDouble#empty()} if disconnected.
   */
  public static OptionalDouble pinToPinLengthBoardUnits(Net net, Pin fromPin, Pin toPin) {
    if (net == null || fromPin == null || toPin == null || net.netList == null) {
      return OptionalDouble.empty();
    }
    if (fromPin == toPin) {
      return OptionalDouble.of(0.0);
    }
    BasicBoard board = net.netList.getBoard();
    if (board == null) {
      return OptionalDouble.empty();
    }
    CopperGraph graph = buildGraph(net, board);
    List<NodeKey> sourceNodes = graph.pinNodes().get(fromPin);
    List<NodeKey> targetNodes = graph.pinNodes().get(toPin);
    if (sourceNodes == null
        || sourceNodes.isEmpty()
        || targetNodes == null
        || targetNodes.isEmpty()) {
      return OptionalDouble.empty();
    }
    Map<NodeKey, Double> distances = dijkstraFrom(sourceNodes, graph.adj());
    double best = Double.MAX_VALUE;
    for (NodeKey target : targetNodes) {
      Double d = distances.get(target);
      if (d != null && d < best) {
        best = d;
      }
    }
    return (best < Double.MAX_VALUE) ? OptionalDouble.of(best) : OptionalDouble.empty();
  }

  /** Summarizes all routed pin-to-pin paths and stub overhead for the logical net. */
  public static PinToPinPathSummary summarize(Net net) {
    if (net == null || net.netList == null || net.netList.getBoard() == null) {
      return new PinToPinPathSummary(0, 0, 0.0, 0.0, 0.0, 0.0, false);
    }
    BasicBoard board = net.netList.getBoard();
    PinToPinResult result = analyze(net);
    double totalCopperBoard = net.getLogicalEffectiveLengthBoardUnits();
    double totalCopperMm = PhysicalLengthUnits.boardToMm(totalCopperBoard, board.communication);
    if (result == null || result.connectedPairCount() == 0) {
      return new PinToPinPathSummary(
          result != null ? result.pinCount() : 0,
          0,
          0.0,
          0.0,
          totalCopperMm,
          totalCopperMm,
          result != null && result.containsConductionArea());
    }
    double minMm = PhysicalLengthUnits.boardToMm(result.minBoardUnits(), board.communication);
    double maxMm = PhysicalLengthUnits.boardToMm(result.maxBoardUnits(), board.communication);
    double stubMm = Math.max(0.0, totalCopperMm - maxMm);
    return new PinToPinPathSummary(
        result.pinCount(),
        result.connectedPairCount(),
        minMm,
        maxMm,
        totalCopperMm,
        stubMm,
        result.containsConductionArea());
  }

  private record PinToPinResult(
      int pinCount,
      int connectedPairCount,
      double minBoardUnits,
      double maxBoardUnits,
      boolean containsConductionArea) {}

  private static PinToPinResult analyze(Net net) {
    if (net == null || net.netList == null) {
      return null;
    }
    BasicBoard board = net.netList.getBoard();
    if (board == null) {
      return null;
    }
    CopperGraph graph = buildGraph(net, board);
    List<Pin> pins = graph.pins();
    if (pins.size() < 2) {
      return new PinToPinResult(pins.size(), 0, 0.0, 0.0, graph.containsConductionArea());
    }
    double minBoard = Double.MAX_VALUE;
    double maxBoard = 0.0;
    int pairs = 0;
    for (int i = 0; i < pins.size(); i++) {
      List<NodeKey> sourceNodes = graph.pinNodes().get(pins.get(i));
      if (sourceNodes == null || sourceNodes.isEmpty()) {
        continue;
      }
      Map<NodeKey, Double> distances = dijkstraFrom(sourceNodes, graph.adj());
      for (int j = i + 1; j < pins.size(); j++) {
        List<NodeKey> targetNodes = graph.pinNodes().get(pins.get(j));
        if (targetNodes == null || targetNodes.isEmpty()) {
          continue;
        }
        double best = Double.MAX_VALUE;
        for (NodeKey target : targetNodes) {
          Double d = distances.get(target);
          if (d != null && d < best) {
            best = d;
          }
        }
        if (best < Double.MAX_VALUE) {
          pairs++;
          if (best < minBoard) {
            minBoard = best;
          }
          if (best > maxBoard) {
            maxBoard = best;
          }
        }
      }
    }
    if (pairs == 0) {
      return new PinToPinResult(pins.size(), 0, 0.0, 0.0, graph.containsConductionArea());
    }
    return new PinToPinResult(
        pins.size(), pairs, minBoard, maxBoard, graph.containsConductionArea());
  }

  private static CopperGraph buildGraph(Net net, BasicBoard board) {
    Collection<Net> subnets = logicalSubnets(net);
    List<Integer> logicalNetNos = new ArrayList<>();
    for (Net subnet : subnets) {
      if (subnet != null) {
        logicalNetNos.add(subnet.netNumber);
      }
    }
    Set<Item> netItems = collectLogicalNetItems(subnets, board);
    boolean containsConductionArea = false;
    Map<NodeKey, List<Edge>> adj = new HashMap<>();
    List<Pin> pins = new ArrayList<>();
    Map<Pin, List<NodeKey>> pinNodes = new IdentityHashMap<>();
    List<Via> vias = new ArrayList<>();
    Map<CoordNetKey, Set<Integer>> layersByCoordNet = new HashMap<>();

    // 1. Add per-subnet trace edges split at every same-subnet interior contact point.
    //    For any item carrying multiple logical subnet numbers (genuine net tie), stitch its
    //    subnet copies at the same coordinate/layer with zero-cost edges.
    for (Item item : netItems) {
      if (item instanceof ConductionArea) {
        containsConductionArea = true;
      } else if (item instanceof Pin pin) {
        pins.add(pin);
        FloatPoint c = pin.getCenter().toFloat();
        int px = (int) Math.round(c.x);
        int py = (int) Math.round(c.y);
        List<Integer> itemNets = itemLogicalNets(pin, logicalNetNos);
        List<NodeKey> nodes = new ArrayList<>();
        for (int netNo : itemNets) {
          for (int layer = pin.firstLayer(); layer <= pin.lastLayer(); layer++) {
            NodeKey key = new NodeKey(px, py, layer, netNo);
            nodes.add(key);
            adj.computeIfAbsent(key, k -> new ArrayList<>());
            layersByCoordNet
                .computeIfAbsent(new CoordNetKey(px, py, netNo), k -> new HashSet<>())
                .add(layer);
          }
        }
        if (itemNets.size() > 1) {
          for (int layer = pin.firstLayer(); layer <= pin.lastLayer(); layer++) {
            stitchItemSubnets(adj, px, py, layer, itemNets);
          }
        }
        pinNodes.put(pin, nodes);
      } else if (item instanceof Via via) {
        vias.add(via);
        List<Integer> itemNets = itemLogicalNets(via, logicalNetNos);
        if (itemNets.size() > 1) {
          FloatPoint c = via.getCenter().toFloat();
          int vx = (int) Math.round(c.x);
          int vy = (int) Math.round(c.y);
          for (int layer = via.firstLayer(); layer <= via.lastLayer(); layer++) {
            for (int netNo : itemNets) {
              layersByCoordNet
                  .computeIfAbsent(new CoordNetKey(vx, vy, netNo), k -> new HashSet<>())
                  .add(layer);
            }
            stitchItemSubnets(adj, vx, vy, layer, itemNets);
          }
        }
      } else if (item instanceof PolylineTrace trace) {
        List<Integer> itemNets = itemLogicalNets(trace, logicalNetNos);
        for (int netNo : itemNets) {
          addSplitTraceEdges(trace, netNo, netItems, adj, layersByCoordNet);
        }
        if (itemNets.size() > 1
            && trace.polyline() != null
            && trace.polyline().cornerCount() >= 2) {
          FloatPoint first = trace.polyline().cornerApprox(0);
          FloatPoint last = trace.polyline().cornerApprox(trace.polyline().cornerCount() - 1);
          stitchItemSubnets(
              adj,
              (int) Math.round(first.x),
              (int) Math.round(first.y),
              trace.getLayer(),
              itemNets);
          stitchItemSubnets(
              adj, (int) Math.round(last.x), (int) Math.round(last.y), trace.getLayer(), itemNets);
        }
      }
    }

    // 1b. Add zero-cost edges for direct overlapping-copper contacts sharing the same subnet.
    for (Pin pin : pins) {
      Collection<Item> contacts = pin.getNormalContacts();
      if (contacts == null || contacts.isEmpty()) {
        continue;
      }
      FloatPoint pc = pin.getCenter().toFloat();
      int px = (int) Math.round(pc.x);
      int py = (int) Math.round(pc.y);
      List<Integer> pinNets = itemLogicalNets(pin, logicalNetNos);
      for (Item neighbor : contacts) {
        if (!netItems.contains(neighbor)) {
          continue;
        }
        if (neighbor instanceof Pin otherPin && otherPin.getId() > pin.getId()) {
          FloatPoint oc = otherPin.getCenter().toFloat();
          int ox = (int) Math.round(oc.x);
          int oy = (int) Math.round(oc.y);
          int lo = Math.max(pin.firstLayer(), otherPin.firstLayer());
          int hi = Math.min(pin.lastLayer(), otherPin.lastLayer());
          for (int netNo : pinNets) {
            if (!otherPin.containsNet(netNo)) {
              continue;
            }
            for (int layer = lo; layer <= hi; layer++) {
              addUndirectedEdge(
                  adj, new NodeKey(px, py, layer, netNo), new NodeKey(ox, oy, layer, netNo), 0.0);
            }
          }
        } else if (neighbor instanceof Via via) {
          FloatPoint vc = via.getCenter().toFloat();
          int vx = (int) Math.round(vc.x);
          int vy = (int) Math.round(vc.y);
          if (vx == px && vy == py) {
            continue;
          }
          int lo = Math.max(pin.firstLayer(), via.firstLayer());
          int hi = Math.min(pin.lastLayer(), via.lastLayer());
          for (int netNo : pinNets) {
            if (!via.containsNet(netNo)) {
              continue;
            }
            for (int layer = lo; layer <= hi; layer++) {
              layersByCoordNet
                  .computeIfAbsent(new CoordNetKey(vx, vy, netNo), k -> new HashSet<>())
                  .add(layer);
              addUndirectedEdge(
                  adj, new NodeKey(px, py, layer, netNo), new NodeKey(vx, vy, layer, netNo), 0.0);
            }
          }
        }
      }
    }

    // 2. Connect multi-layer pins across their spanned layers (per subnet) and connect vias across
    //    distinct layers with barrel Z-span (per subnet).
    double fallbackBoardUnits = (board.rules != null) ? board.rules.getEffectiveViaLength() : 0.0;
    for (Pin pin : pins) {
      if (pin.firstLayer() < pin.lastLayer()) {
        FloatPoint c = pin.getCenter().toFloat();
        int px = (int) Math.round(c.x);
        int py = (int) Math.round(c.y);
        List<Integer> spanLayers = new ArrayList<>();
        for (int layer = pin.firstLayer(); layer <= pin.lastLayer(); layer++) {
          spanLayers.add(layer);
        }
        for (int netNo : itemLogicalNets(pin, logicalNetNos)) {
          addLayerSpanEdges(adj, px, py, netNo, spanLayers, board, fallbackBoardUnits);
        }
      }
    }
    for (Via via : vias) {
      FloatPoint c = via.getCenter().toFloat();
      int vx = (int) Math.round(c.x);
      int vy = (int) Math.round(c.y);
      for (int netNo : itemLogicalNets(via, logicalNetNos)) {
        Set<Integer> layers = layersByCoordNet.get(new CoordNetKey(vx, vy, netNo));
        if (layers == null || layers.size() < 2) {
          continue;
        }
        List<Integer> spanLayers = new ArrayList<>();
        for (int layer : layers) {
          if (layer >= via.firstLayer() && layer <= via.lastLayer()) {
            spanLayers.add(layer);
          }
        }
        Collections.sort(spanLayers);
        addLayerSpanEdges(adj, vx, vy, netNo, spanLayers, board, fallbackBoardUnits);
      }
    }

    pins.sort(Comparator.comparingInt(Item::getId));
    return new CopperGraph(adj, pins, pinNodes, containsConductionArea);
  }

  private static void stitchItemSubnets(
      Map<NodeKey, List<Edge>> adj, int x, int y, int layer, List<Integer> itemNets) {
    int anchorNet = itemNets.get(0);
    NodeKey anchor = new NodeKey(x, y, layer, anchorNet);
    for (int i = 1; i < itemNets.size(); i++) {
      addUndirectedEdge(adj, anchor, new NodeKey(x, y, layer, itemNets.get(i)), 0.0);
    }
  }

  private static List<Integer> itemLogicalNets(Item item, List<Integer> logicalNetNos) {
    List<Integer> result = new ArrayList<>(1);
    for (int netNo : logicalNetNos) {
      if (item.containsNet(netNo)) {
        result.add(netNo);
      }
    }
    return result;
  }

  private static void addLayerSpanEdges(
      Map<NodeKey, List<Edge>> adj,
      int x,
      int y,
      int netNo,
      List<Integer> sortedLayers,
      BasicBoard board,
      double fallbackBoardUnits) {
    for (int i = 0; i < sortedLayers.size(); i++) {
      for (int j = i + 1; j < sortedLayers.size(); j++) {
        int l1 = sortedLayers.get(i);
        int l2 = sortedLayers.get(j);
        double spanMm =
            (board.layerStructure != null) ? board.layerStructure.viaLengthMm(l1, l2) : 0.0;
        double weight =
            (spanMm > 0.0)
                ? PhysicalLengthUnits.mmToBoard(spanMm, board.communication)
                : Math.max(0.0, fallbackBoardUnits);
        addUndirectedEdge(adj, new NodeKey(x, y, l1, netNo), new NodeKey(x, y, l2, netNo), weight);
      }
    }
  }

  private static void addSplitTraceEdges(
      PolylineTrace trace,
      int netNo,
      Set<Item> netItems,
      Map<NodeKey, List<Edge>> adj,
      Map<CoordNetKey, Set<Integer>> layersByCoordNet) {
    Polyline poly = trace.polyline();
    if (poly == null || poly.cornerCount() < 2) {
      return;
    }
    int layer = trace.getLayer();
    double[] cumLen = new double[poly.cornerCount()];
    for (int i = 1; i < poly.cornerCount(); i++) {
      FloatPoint p0 = poly.cornerApprox(i - 1);
      FloatPoint p1 = poly.cornerApprox(i);
      cumLen[i] = cumLen[i - 1] + Math.hypot(p1.x - p0.x, p1.y - p0.y);
    }

    List<ContactStop> stops = new ArrayList<>();
    FloatPoint first = poly.cornerApprox(0);
    FloatPoint last = poly.cornerApprox(poly.cornerCount() - 1);
    stops.add(new ContactStop(0.0, nodeAt(first, layer, netNo, layersByCoordNet)));
    stops.add(
        new ContactStop(
            cumLen[poly.cornerCount() - 1], nodeAt(last, layer, netNo, layersByCoordNet)));

    double snapTol = Math.max(trace.getHalfWidth() * 2.0 + 5.0, 20.0);
    Collection<Item> contacts = trace.getNormalContacts();
    if (contacts != null) {
      for (Item neighbor : contacts) {
        if (!netItems.contains(neighbor) || !neighbor.containsNet(netNo)) {
          continue;
        }
        if (neighbor instanceof Pin pin) {
          addProjectedStop(
              poly, cumLen, pin.getCenter().toFloat(), layer, netNo, stops, layersByCoordNet);
        } else if (neighbor instanceof Via via) {
          addProjectedStop(
              poly, cumLen, via.getCenter().toFloat(), layer, netNo, stops, layersByCoordNet);
        } else if (neighbor instanceof PolylineTrace other && other.polyline() != null) {
          Polyline op = other.polyline();
          if (op.cornerCount() >= 2) {
            addProjectedStopIfNear(
                poly, cumLen, op.cornerApprox(0), layer, netNo, snapTol, stops, layersByCoordNet);
            addProjectedStopIfNear(
                poly,
                cumLen,
                op.cornerApprox(op.cornerCount() - 1),
                layer,
                netNo,
                snapTol,
                stops,
                layersByCoordNet);
          }
        }
      }
    }

    stops.sort(Comparator.comparingDouble(ContactStop::arcLen).thenComparing(ContactStop::node));
    for (int i = 1; i < stops.size(); i++) {
      ContactStop prev = stops.get(i - 1);
      ContactStop cur = stops.get(i);
      if (prev.node().equals(cur.node())) {
        continue;
      }
      double w = Math.max(0.0, cur.arcLen() - prev.arcLen());
      addUndirectedEdge(adj, prev.node(), cur.node(), w);
    }
  }

  private static void addProjectedStop(
      Polyline poly,
      double[] cumLen,
      FloatPoint pt,
      int layer,
      int netNo,
      List<ContactStop> stops,
      Map<CoordNetKey, Set<Integer>> layersByCoordNet) {
    double arcLen = projectOntoPolyline(poly, cumLen, pt);
    stops.add(new ContactStop(arcLen, nodeAt(pt, layer, netNo, layersByCoordNet)));
  }

  private static void addProjectedStopIfNear(
      Polyline poly,
      double[] cumLen,
      FloatPoint pt,
      int layer,
      int netNo,
      double tol,
      List<ContactStop> stops,
      Map<CoordNetKey, Set<Integer>> layersByCoordNet) {
    double[] res = projectOntoPolylineWithDistance(poly, cumLen, pt);
    if (res[1] <= tol) {
      stops.add(new ContactStop(res[0], nodeAt(pt, layer, netNo, layersByCoordNet)));
    }
  }

  private static double projectOntoPolyline(Polyline poly, double[] cumLen, FloatPoint pt) {
    return projectOntoPolylineWithDistance(poly, cumLen, pt)[0];
  }

  private static double[] projectOntoPolylineWithDistance(
      Polyline poly, double[] cumLen, FloatPoint pt) {
    double bestDist = Double.MAX_VALUE;
    double bestArc = 0.0;
    for (int i = 0; i < poly.cornerCount() - 1; i++) {
      FloatPoint a = poly.cornerApprox(i);
      FloatPoint b = poly.cornerApprox(i + 1);
      double vx = b.x - a.x;
      double vy = b.y - a.y;
      double lenSq = vx * vx + vy * vy;
      double t = 0.0;
      if (lenSq > 1e-12) {
        t = Math.max(0.0, Math.min(1.0, ((pt.x - a.x) * vx + (pt.y - a.y) * vy) / lenSq));
      }
      double px = a.x + t * vx;
      double py = a.y + t * vy;
      double d = Math.hypot(pt.x - px, pt.y - py);
      if (d < bestDist) {
        bestDist = d;
        bestArc = cumLen[i] + t * Math.sqrt(lenSq);
      }
    }
    return new double[] {bestArc, bestDist};
  }

  private static NodeKey nodeAt(
      FloatPoint p, int layer, int netNo, Map<CoordNetKey, Set<Integer>> layersByCoordNet) {
    int x = (int) Math.round(p.x);
    int y = (int) Math.round(p.y);
    layersByCoordNet.computeIfAbsent(new CoordNetKey(x, y, netNo), k -> new HashSet<>()).add(layer);
    return new NodeKey(x, y, layer, netNo);
  }

  private static void addUndirectedEdge(
      Map<NodeKey, List<Edge>> adj, NodeKey a, NodeKey b, double weight) {
    adj.computeIfAbsent(a, k -> new ArrayList<>()).add(new Edge(b, weight));
    adj.computeIfAbsent(b, k -> new ArrayList<>()).add(new Edge(a, weight));
  }

  private static Collection<Net> logicalSubnets(Net net) {
    Collection<Net> subnets =
        (net.name != null && net.netList != null) ? net.netList.get(net.name) : List.of(net);
    return (subnets == null || subnets.isEmpty()) ? List.of(net) : subnets;
  }

  private static Set<Item> collectLogicalNetItems(Collection<Net> subnets, BasicBoard board) {
    Set<Item> items = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Net subnet : subnets) {
      if (subnet == null) {
        continue;
      }
      for (Item item : board.getConnectableItems(subnet.netNumber)) {
        if (item != null
            && item.isOnTheBoard()
            && (item instanceof Pin
                || item instanceof Trace
                || item instanceof Via
                || item instanceof ConductionArea)) {
          items.add(item);
        }
      }
    }
    return items;
  }

  private static Map<NodeKey, Double> dijkstraFrom(
      List<NodeKey> sources, Map<NodeKey, List<Edge>> adj) {
    Map<NodeKey, Double> dist = new HashMap<>();
    PriorityQueue<QueueEntry> queue = new PriorityQueue<>();
    for (NodeKey src : sources) {
      if (dist.putIfAbsent(src, 0.0) == null) {
        queue.add(new QueueEntry(0.0, src));
      }
    }
    while (!queue.isEmpty()) {
      QueueEntry current = queue.poll();
      Double best = dist.get(current.node());
      if (best != null && current.distance() > best + 1e-9) {
        continue;
      }
      List<Edge> edges = adj.get(current.node());
      if (edges == null) {
        continue;
      }
      for (Edge edge : edges) {
        double nextDist = current.distance() + edge.weight();
        Double prev = dist.get(edge.to());
        if (prev == null || nextDist < prev - 1e-9) {
          dist.put(edge.to(), nextDist);
          queue.add(new QueueEntry(nextDist, edge.to()));
        }
      }
    }
    return dist;
  }
}
