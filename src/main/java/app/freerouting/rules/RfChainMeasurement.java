package app.freerouting.rules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Measures RF-chain inputs from board copper. For {@code v23_measured} this matches the v23
 * measurer, including choices that differ from {@code MEASURING.md}. A missing value stays {@code
 * null}. A measured zero stays zero.
 */
public final class RfChainMeasurement {

  public static final String[] INPUT_KEYS = {
    "path_length_mm",
    "chain_copper_length_mm",
    "bend_count",
    "stub_count",
    "stub_length_total_mm",
    "return_via_count",
    "return_via_min_mm",
    "return_via_mean_mm",
    "ground_gap_min_mm",
    "ground_gap_mean_mm",
    "width_mean_mm",
    "width_min_mm",
    "width_max_mm",
    "z0_mean_ohm",
    "z0_std_ohm",
    "z0_min_ohm",
    "z0_max_ohm",
    "start_end_distance_mm",
    "n_signal_vias",
    "series_hop_count",
    "path_connected",
    "dielectric_height_mm",
    "epsilon_r",
    "copper_thickness_mm"
  };

  // Matches the v23 measurer: contact and ground-gap distances use a 0.05 mm margin.
  private static final double CONTACT_MM = 0.05;
  private static final double BEND_DEG = 15.0;
  private static final double COLLINEAR_DEG = 1.0;
  private static final double RETURN_VIA_RADIUS_MM = 3.0;
  private static final String[] POWER_PREFIXES = {
    "VCC", "VDD", "VSS", "VEE", "VIN", "VBUS", "VBAT", "3V3", "3.3V", "5V", "+3V3", "+5V", "+VIN"
  };

  private RfChainMeasurement() {}

  /** Measured inputs, or a refusal reason when the chain cannot be measured. */
  public record Result(boolean ok, String reason, Map<String, Double> inputs) {}

  /**
   * Measures a Freerouting layout for scoring. Connected straight segments that lie in line and
   * have the same net, layer and width are joined first. A pad, via or branch stops the join.
   * Splitting a straight trace must then not change the score.
   */
  public static Result measureForScoring(
      RfMeasuredGeometry.Board board, String startPad, String endPad) {
    return measure(joinStraightSegments(board), startPad, endPad);
  }

  /** Measures the chain from {@code startPad} to {@code endPad} with segments as stored. */
  public static Result measure(RfMeasuredGeometry.Board board, String startPad, String endPad) {
    Map<String, Double> missing = missingInputs();
    if (board == null || board.pads() == null || board.pads().isEmpty()) {
      return new Result(false, "board_has_no_pads", missing);
    }
    RfMeasuredGeometry.Pad start = findPad(board, startPad);
    RfMeasuredGeometry.Pad end = findPad(board, endPad);
    if (start == null) {
      return new Result(false, "start_pad_not_found", missing);
    }
    if (end == null) {
      return new Result(false, "end_pad_not_found", missing);
    }
    ChainWalk walk = walkChain(board, start, end);
    if (walk.nets.isEmpty()) {
      return new Result(false, "chain cannot be measured", missing);
    }
    Set<String> nets = new HashSet<>(walk.nets);
    List<RfMeasuredGeometry.Track> chainTracks = new ArrayList<>();
    for (RfMeasuredGeometry.Track track : board.tracks()) {
      if (nets.contains(track.net())) {
        chainTracks.add(track);
      }
    }
    List<RfMeasuredGeometry.Via> signalVias = new ArrayList<>();
    for (RfMeasuredGeometry.Via via : board.vias()) {
      if (nets.contains(via.net())) {
        signalVias.add(via);
      }
    }
    Map<String, Double> inputs = missingInputs();
    inputs.put("chain_copper_length_mm", chainTracks.isEmpty() ? null : copperLength(chainTracks));
    inputs.put(
        "n_signal_vias",
        chainTracks.isEmpty() && signalVias.isEmpty() ? null : (double) signalVias.size());
    inputs.put("series_hop_count", (double) walk.hops);
    inputs.put("start_end_distance_mm", dist(start.xMm(), start.yMm(), end.xMm(), end.yMm()));
    inputs.put("dielectric_height_mm", board.stackup().dielectricHeightMm());
    inputs.put("epsilon_r", board.stackup().epsilonR());
    inputs.put("copper_thickness_mm", board.stackup().copperThicknessMm());
    fillWidthAndImpedance(inputs, chainTracks, board.stackup());

    Graph graph = buildGraph(board, nets);
    List<String> startKeys = padKeys(graph, start);
    List<String> endKeys = padKeys(graph, end);
    Path path = shortestPath(graph, startKeys, endKeys);
    List<double[]> pathPoints = new ArrayList<>();
    if (path != null) {
      inputs.put("path_connected", 1.0);
      inputs.put("path_length_mm", path.lengthMm);
      pathPoints = mergePolyline(path.points);
      inputs.put("bend_count", (double) bendCount(pathPoints));
    } else {
      inputs.put("path_connected", 0.0);
      inputs.put("path_length_mm", null);
      List<double[]> fallback = longestTrackPolyline(chainTracks);
      if (!fallback.isEmpty()) {
        pathPoints = mergePolyline(fallback);
        inputs.put("bend_count", (double) bendCount(pathPoints));
      }
    }
    if (pathPoints.isEmpty()) {
      inputs.put("stub_count", null);
      inputs.put("stub_length_total_mm", null);
    } else {
      int stubs = 0;
      double stubLength = 0.0;
      for (RfMeasuredGeometry.Track track : chainTracks) {
        if (!trackOnPath(track, pathPoints)) {
          stubs++;
          stubLength += trackLength(track);
        }
      }
      inputs.put("stub_count", (double) stubs);
      inputs.put("stub_length_total_mm", stubLength);
    }
    fillReturnVias(inputs, board, chainTracks);
    fillGroundGap(inputs, board, chainTracks);
    String reason = walk.reached ? null : "end_net_not_reached";
    return new Result(true, reason, inputs);
  }

  /**
   * Real side-branch copper of a chain, in millimetres. Unlike {@code stub_length_total_mm}, a
   * track that is only partly on the signal path contributes only the part that lies off the path.
   */
  public static double sideBranchLengthMm(
      RfMeasuredGeometry.Board board, String startPad, String endPad) {
    Result measured = measureForScoring(board, startPad, endPad);
    if (!measured.ok()) {
      return Double.NaN;
    }
    RfMeasuredGeometry.Board joined = joinStraightSegments(board);
    RfMeasuredGeometry.Pad start = findPad(joined, startPad);
    RfMeasuredGeometry.Pad end = findPad(joined, endPad);
    if (start == null || end == null) {
      return Double.NaN;
    }
    ChainWalk walk = walkChain(joined, start, end);
    if (walk.nets.isEmpty()) {
      return Double.NaN;
    }
    Set<String> nets = new HashSet<>(walk.nets);
    List<RfMeasuredGeometry.Track> chainTracks = new ArrayList<>();
    for (RfMeasuredGeometry.Track track : joined.tracks()) {
      if (nets.contains(track.net())) {
        chainTracks.add(track);
      }
    }
    Graph graph = buildGraph(joined, nets);
    Path path = shortestPath(graph, padKeys(graph, start), padKeys(graph, end));
    List<double[]> pathPoints;
    if (path != null) {
      pathPoints = mergePolyline(path.points);
    } else {
      pathPoints = mergePolyline(longestTrackPolyline(chainTracks));
    }
    if (pathPoints.size() < 2) {
      return Double.NaN;
    }
    double off = 0.0;
    int samples = 40;
    for (RfMeasuredGeometry.Track track : chainTracks) {
      double length = trackLength(track);
      double tolerance = 0.5 * track.widthMm() + CONTACT_MM;
      for (int i = 0; i < samples; i++) {
        double a = i / (double) samples;
        double b = (i + 1) / (double) samples;
        double mx = track.x1Mm() + (track.x2Mm() - track.x1Mm()) * 0.5 * (a + b);
        double my = track.y1Mm() + (track.y2Mm() - track.y1Mm()) * 0.5 * (a + b);
        if (distanceToPolyline(mx, my, pathPoints) > tolerance) {
          off += length / samples;
        }
      }
    }
    return off;
  }

  /** Corners on the signal path whose heading change is 90 degrees or sharper. */
  public static int sharpCornerCount(
      RfMeasuredGeometry.Board board, String startPad, String endPad) {
    Result measured = measureForScoring(board, startPad, endPad);
    if (!measured.ok()) {
      return -1;
    }
    RfMeasuredGeometry.Board joined = joinStraightSegments(board);
    RfMeasuredGeometry.Pad start = findPad(joined, startPad);
    RfMeasuredGeometry.Pad end = findPad(joined, endPad);
    if (start == null || end == null) {
      return -1;
    }
    ChainWalk walk = walkChain(joined, start, end);
    if (walk.nets.isEmpty()) {
      return -1;
    }
    Set<String> nets = new HashSet<>(walk.nets);
    List<RfMeasuredGeometry.Track> chainTracks = new ArrayList<>();
    for (RfMeasuredGeometry.Track track : joined.tracks()) {
      if (nets.contains(track.net())) {
        chainTracks.add(track);
      }
    }
    Graph graph = buildGraph(joined, nets);
    Path path = shortestPath(graph, padKeys(graph, start), padKeys(graph, end));
    List<double[]> pathPoints =
        path != null
            ? mergePolyline(path.points)
            : mergePolyline(longestTrackPolyline(chainTracks));
    return sharpCorners(pathPoints);
  }

  /** True when the net name is a power or ground net. */
  public static boolean isPowerOrGround(String name) {
    String net = name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
    if (net.isEmpty()) {
      return false;
    }
    if (net.equals("GND") || net.startsWith("GND") || net.endsWith("GND")) {
      return true;
    }
    for (String prefix : POWER_PREFIXES) {
      if (net.startsWith(prefix)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Return-via nets used by the v23 measurer: a power or ground net whose name contains {@code
   * GND}. Matches the v23 measurer.
   */
  public static boolean isReturnViaNet(String name) {
    return isPowerOrGround(name) && name != null && name.toUpperCase(Locale.ROOT).contains("GND");
  }

  private static Map<String, Double> missingInputs() {
    Map<String, Double> inputs = new LinkedHashMap<>();
    for (String key : INPUT_KEYS) {
      inputs.put(key, null);
    }
    return inputs;
  }

  private static RfMeasuredGeometry.Pad findPad(RfMeasuredGeometry.Board board, String padId) {
    if (padId == null || !padId.contains(".")) {
      return null;
    }
    int dot = padId.indexOf('.');
    String ref = padId.substring(0, dot);
    String number = padId.substring(dot + 1);
    RfMeasuredGeometry.Pad first = null;
    RfMeasuredGeometry.Pad signal = null;
    for (RfMeasuredGeometry.Pad pad : board.pads()) {
      if (!ref.equals(pad.ref()) || !number.equals(pad.number())) {
        continue;
      }
      if (first == null) {
        first = pad;
      }
      if (signal == null && !isPowerOrGround(pad.net())) {
        signal = pad;
      }
    }
    return signal != null ? signal : first;
  }

  private record ChainWalk(List<String> nets, int hops, boolean reached) {}

  private static ChainWalk walkChain(
      RfMeasuredGeometry.Board board, RfMeasuredGeometry.Pad start, RfMeasuredGeometry.Pad end) {
    if (start.net() == null || start.net().isEmpty() || isPowerOrGround(start.net())) {
      return new ChainWalk(List.of(), 0, false);
    }
    if (start.net().equals(end.net())) {
      return new ChainWalk(List.of(start.net()), 0, true);
    }
    Map<String, List<RfMeasuredGeometry.Pad>> padsByRef = new HashMap<>();
    for (RfMeasuredGeometry.Footprint footprint : board.footprints()) {
      padsByRef.put(footprint.ref(), footprint.pads());
    }
    Map<String, List<RfMeasuredGeometry.Pad>> padsByNet = new HashMap<>();
    for (RfMeasuredGeometry.Pad pad : board.pads()) {
      if (pad.net() != null && !pad.net().isEmpty()) {
        padsByNet.computeIfAbsent(pad.net(), key -> new ArrayList<>()).add(pad);
      }
    }
    Set<String> trackNets = new HashSet<>();
    for (RfMeasuredGeometry.Track track : board.tracks()) {
      if (track.net() != null && !track.net().isEmpty()) {
        trackNets.add(track.net());
      }
    }
    Map<String, String> previous = new HashMap<>();
    Map<String, Integer> hops = new HashMap<>();
    previous.put(start.net(), null);
    hops.put(start.net(), 0);
    List<String> queue = new ArrayList<>();
    queue.add(start.net());
    for (int index = 0; index < queue.size(); index++) {
      String net = queue.get(index);
      if (net.equals(end.net())) {
        break;
      }
      for (RfMeasuredGeometry.Pad pad : padsByNet.getOrDefault(net, List.of())) {
        List<RfMeasuredGeometry.Pad> partners = padsByRef.getOrDefault(pad.ref(), List.of());
        Set<String> signalNumbers = new HashSet<>();
        List<RfMeasuredGeometry.Pad> signalPartners = new ArrayList<>();
        for (RfMeasuredGeometry.Pad partner : partners) {
          if (partner.net() != null
              && !partner.net().isEmpty()
              && !isPowerOrGround(partner.net())) {
            signalPartners.add(partner);
            signalNumbers.add(partner.number());
          }
        }
        boolean large = signalNumbers.size() > 4;
        for (RfMeasuredGeometry.Pad partner : signalPartners) {
          String other = partner.net();
          if (other.equals(net) || previous.containsKey(other)) {
            continue;
          }
          if (large && !other.equals(end.net()) && !trackNets.contains(other)) {
            continue;
          }
          previous.put(other, net);
          hops.put(other, hops.get(net) + 1);
          queue.add(other);
        }
      }
    }
    if (!previous.containsKey(end.net())) {
      return new ChainWalk(List.of(start.net()), 0, false);
    }
    List<String> nets = new ArrayList<>();
    String current = end.net();
    while (current != null) {
      nets.add(current);
      current = previous.get(current);
    }
    java.util.Collections.reverse(nets);
    return new ChainWalk(nets, hops.get(end.net()), true);
  }

  private static void fillWidthAndImpedance(
      Map<String, Double> inputs,
      List<RfMeasuredGeometry.Track> tracks,
      RfMeasuredGeometry.Stackup stackup) {
    List<Double> widths = new ArrayList<>();
    List<Double> impedances = new ArrayList<>();
    for (RfMeasuredGeometry.Track track : tracks) {
      if (track.widthMm() <= 0.0) {
        continue;
      }
      widths.add(track.widthMm());
      Double z0 =
          impedance(
              track.widthMm(),
              stackup.dielectricHeightMm(),
              stackup.copperThicknessMm(),
              stackup.epsilonR());
      if (z0 != null) {
        impedances.add(z0);
      }
    }
    if (widths.isEmpty()) {
      return;
    }
    double widthSum = 0.0;
    double widthMin = widths.get(0);
    double widthMax = widths.get(0);
    for (double width : widths) {
      widthSum += width;
      widthMin = Math.min(widthMin, width);
      widthMax = Math.max(widthMax, width);
    }
    inputs.put("width_mean_mm", widthSum / widths.size());
    inputs.put("width_min_mm", widthMin);
    inputs.put("width_max_mm", widthMax);
    if (impedances.isEmpty()) {
      return;
    }
    double sum = 0.0;
    double zMin = impedances.get(0);
    double zMax = impedances.get(0);
    for (double z0 : impedances) {
      sum += z0;
      zMin = Math.min(zMin, z0);
      zMax = Math.max(zMax, z0);
    }
    double mean = sum / impedances.size();
    double variance = 0.0;
    for (double z0 : impedances) {
      double delta = z0 - mean;
      variance += delta * delta;
    }
    inputs.put("z0_mean_ohm", mean);
    inputs.put("z0_std_ohm", Math.sqrt(variance / impedances.size()));
    inputs.put("z0_min_ohm", zMin);
    inputs.put("z0_max_ohm", zMax);
  }

  /** Hammerstad-Jensen microstrip impedance, or {@code null} when it cannot be computed. */
  static Double impedance(double widthMm, double heightMm, Double thicknessMm, Double epsilonR) {
    if (widthMm <= 0.0 || heightMm <= 0.0 || epsilonR == null || epsilonR <= 1.0) {
      return null;
    }
    double thickness = thicknessMm == null ? 0.0 : Math.max(thicknessMm, 0.0);
    double effective = effectiveWidth(widthMm, heightMm, thickness);
    double u = effective / heightMm;
    if (u <= 0.0) {
      return null;
    }
    double a =
        1.0
            + Math.log((Math.pow(u, 4) + Math.pow(u / 52.0, 2)) / (Math.pow(u, 4) + 0.432)) / 49.0
            + Math.log(1.0 + Math.pow(u / 18.1, 3)) / 18.7;
    double b = 0.564 * Math.pow((epsilonR - 0.9) / (epsilonR + 3.0), 0.053);
    double eeff =
        (epsilonR + 1.0) / 2.0 + (epsilonR - 1.0) / 2.0 * Math.pow(1.0 + 10.0 / u, -a * b);
    double factor = 6.0 + (2.0 * Math.PI - 6.0) * Math.exp(-Math.pow(30.666 / u, 0.7528));
    double z01 = 60.0 * Math.log(factor / u + Math.sqrt(1.0 + Math.pow(2.0 / u, 2)));
    return z01 / Math.sqrt(eeff);
  }

  private static double effectiveWidth(double widthMm, double heightMm, double thicknessMm) {
    if (thicknessMm <= 0.0) {
      return widthMm;
    }
    double u = widthMm / heightMm;
    double delta;
    if (u > 1.0 / (2.0 * Math.PI)) {
      delta = (thicknessMm / Math.PI) * (1.0 + Math.log(2.0 * heightMm / thicknessMm));
    } else {
      delta = (thicknessMm / Math.PI) * (1.0 + Math.log(4.0 * Math.PI * widthMm / thicknessMm));
    }
    return widthMm + delta;
  }

  private static final class Graph {
    final Map<String, double[]> nodes = new LinkedHashMap<>();
    final Map<String, List<Edge>> edges = new HashMap<>();
  }

  private record Edge(String next, double weight) {}

  private static Graph buildGraph(RfMeasuredGeometry.Board board, Set<String> nets) {
    Graph graph = new Graph();
    List<RfMeasuredGeometry.Track> tracks = new ArrayList<>();
    List<RfMeasuredGeometry.Via> vias = new ArrayList<>();
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    for (RfMeasuredGeometry.Track track : board.tracks()) {
      if (nets.contains(track.net())) {
        tracks.add(track);
      }
    }
    for (RfMeasuredGeometry.Via via : board.vias()) {
      if (nets.contains(via.net())) {
        vias.add(via);
      }
    }
    for (RfMeasuredGeometry.Pad pad : board.pads()) {
      if (nets.contains(pad.net())) {
        pads.add(pad);
      }
    }
    List<End> ends = new ArrayList<>();
    for (int i = 0; i < tracks.size(); i++) {
      RfMeasuredGeometry.Track track = tracks.get(i);
      String a = addNode(graph, "t:" + i + ":0", track.x1Mm(), track.y1Mm());
      String b = addNode(graph, "t:" + i + ":1", track.x2Mm(), track.y2Mm());
      double length = trackLength(track);
      connect(graph, a, b, length);
      ends.add(new End(a, track.x1Mm(), track.y1Mm(), track));
      ends.add(new End(b, track.x2Mm(), track.y2Mm(), track));
    }
    for (int i = 0; i < pads.size(); i++) {
      RfMeasuredGeometry.Pad pad = pads.get(i);
      String padKey = addNode(graph, "p:" + pad.id() + ":" + i, pad.xMm(), pad.yMm());
      for (End end : ends) {
        if (tracksTouchPad(end.track, pad)
            || dist(end.x, end.y, pad.xMm(), pad.yMm()) <= padRadius(pad)) {
          connect(graph, padKey, end.key, dist(end.x, end.y, pad.xMm(), pad.yMm()));
        }
      }
      for (int j = 0; j < vias.size(); j++) {
        RfMeasuredGeometry.Via via = vias.get(j);
        if (viaTouchesPad(via, pad)) {
          String viaKey = addNode(graph, "v:" + j, via.xMm(), via.yMm());
          connect(graph, padKey, viaKey, dist(via.xMm(), via.yMm(), pad.xMm(), pad.yMm()));
        }
      }
    }
    for (int j = 0; j < vias.size(); j++) {
      RfMeasuredGeometry.Via via = vias.get(j);
      String viaKey = addNode(graph, "v:" + j, via.xMm(), via.yMm());
      for (End end : ends) {
        if (viaTouchesTrack(via, end.track)
            || dist(end.x, end.y, via.xMm(), via.yMm()) <= 0.5 * via.sizeMm() + CONTACT_MM) {
          connect(graph, viaKey, end.key, dist(end.x, end.y, via.xMm(), via.yMm()));
        }
      }
    }
    for (int i = 0; i < ends.size(); i++) {
      for (int j = i + 1; j < ends.size(); j++) {
        End left = ends.get(i);
        End right = ends.get(j);
        double distance = dist(left.x, left.y, right.x, right.y);
        if (distance <= CONTACT_MM) {
          connect(graph, left.key, right.key, distance);
        } else if (left.track.net().equals(right.track.net())
            && distance <= 0.5 * (left.track.widthMm() + right.track.widthMm()) + CONTACT_MM
            && distance <= 0.2) {
          connect(graph, left.key, right.key, distance);
        }
      }
    }
    Map<String, List<IndexedPad>> byRef = new HashMap<>();
    for (int i = 0; i < pads.size(); i++) {
      byRef
          .computeIfAbsent(pads.get(i).ref(), key -> new ArrayList<>())
          .add(new IndexedPad(i, pads.get(i)));
    }
    for (List<IndexedPad> group : byRef.values()) {
      for (int a = 0; a < group.size(); a++) {
        for (int b = a + 1; b < group.size(); b++) {
          RfMeasuredGeometry.Pad left = group.get(a).pad;
          RfMeasuredGeometry.Pad right = group.get(b).pad;
          if (left.net().equals(right.net())) {
            continue;
          }
          String leftKey = "p:" + left.id() + ":" + group.get(a).index;
          String rightKey = "p:" + right.id() + ":" + group.get(b).index;
          if (!graph.nodes.containsKey(leftKey) || !graph.nodes.containsKey(rightKey)) {
            continue;
          }
          connect(graph, leftKey, rightKey, dist(left.xMm(), left.yMm(), right.xMm(), right.yMm()));
        }
      }
    }
    return graph;
  }

  private record End(String key, double x, double y, RfMeasuredGeometry.Track track) {}

  private record IndexedPad(int index, RfMeasuredGeometry.Pad pad) {}

  private static String addNode(Graph graph, String key, double x, double y) {
    graph.nodes.putIfAbsent(key, new double[] {x, y});
    graph.edges.computeIfAbsent(key, unused -> new ArrayList<>());
    return key;
  }

  private static void connect(Graph graph, String a, String b, double weight) {
    graph.edges.get(a).add(new Edge(b, weight));
    graph.edges.get(b).add(new Edge(a, weight));
  }

  private static List<String> padKeys(Graph graph, RfMeasuredGeometry.Pad pad) {
    List<String> keys = new ArrayList<>();
    for (Map.Entry<String, double[]> node : graph.nodes.entrySet()) {
      if (node.getKey().startsWith("p:" + pad.id() + ":")) {
        keys.add(node.getKey());
      }
    }
    if (keys.isEmpty()) {
      for (Map.Entry<String, double[]> node : graph.nodes.entrySet()) {
        if (node.getKey().startsWith("p:")
            && dist(node.getValue()[0], node.getValue()[1], pad.xMm(), pad.yMm()) < 1.0e-6) {
          keys.add(node.getKey());
        }
      }
    }
    return keys;
  }

  private record Path(List<double[]> points, double lengthMm) {}

  private record QueueNode(double distance, String key) implements Comparable<QueueNode> {
    @Override
    public int compareTo(QueueNode other) {
      int byDistance = Double.compare(distance, other.distance);
      return byDistance != 0 ? byDistance : key.compareTo(other.key);
    }
  }

  private static Path shortestPath(Graph graph, List<String> starts, List<String> ends) {
    if (starts.isEmpty() || ends.isEmpty()) {
      return null;
    }
    Set<String> endSet = new HashSet<>(ends);
    Set<String> startSet = new HashSet<>(starts);
    Map<String, Double> distance = new HashMap<>();
    Map<String, String> previous = new HashMap<>();
    PriorityQueue<QueueNode> queue = new PriorityQueue<>();
    for (String start : starts) {
      distance.put(start, 0.0);
      queue.add(new QueueNode(0.0, start));
    }
    String found = null;
    while (!queue.isEmpty()) {
      QueueNode node = queue.poll();
      if (node.distance > distance.getOrDefault(node.key, Double.POSITIVE_INFINITY)) {
        continue;
      }
      if (endSet.contains(node.key)) {
        found = node.key;
        break;
      }
      for (Edge edge : graph.edges.getOrDefault(node.key, List.of())) {
        double next = node.distance + edge.weight;
        if (next < distance.getOrDefault(edge.next, Double.POSITIVE_INFINITY)) {
          distance.put(edge.next, next);
          previous.put(edge.next, node.key);
          queue.add(new QueueNode(next, edge.next));
        }
      }
    }
    if (found == null) {
      return null;
    }
    List<String> keys = new ArrayList<>();
    String current = found;
    keys.add(current);
    while (!startSet.contains(current)) {
      current = previous.get(current);
      keys.add(current);
    }
    java.util.Collections.reverse(keys);
    List<double[]> points = new ArrayList<>();
    for (String key : keys) {
      points.add(graph.nodes.get(key));
    }
    return new Path(points, distance.get(found));
  }

  private static List<double[]> mergePolyline(List<double[]> points) {
    if (points.size() <= 2) {
      return new ArrayList<>(points);
    }
    List<double[]> merged = new ArrayList<>();
    merged.add(points.get(0));
    for (int i = 1; i < points.size() - 1; i++) {
      double[] previous = merged.get(merged.size() - 1);
      double[] current = points.get(i);
      double[] next = points.get(i + 1);
      if (dist(previous[0], previous[1], current[0], current[1]) < 1.0e-9) {
        continue;
      }
      double headingIn = heading(previous[0], previous[1], current[0], current[1]);
      double headingOut = heading(current[0], current[1], next[0], next[1]);
      if (angleDelta(headingIn, headingOut) <= COLLINEAR_DEG) {
        continue;
      }
      merged.add(current);
    }
    double[] last = points.get(points.size() - 1);
    double[] tail = merged.get(merged.size() - 1);
    if (dist(tail[0], tail[1], last[0], last[1]) >= 1.0e-9) {
      merged.add(last);
    }
    return merged;
  }

  private static int bendCount(List<double[]> points) {
    List<double[]> merged = mergePolyline(points);
    int bends = 0;
    for (int i = 1; i < merged.size() - 1; i++) {
      double headingIn =
          heading(merged.get(i - 1)[0], merged.get(i - 1)[1], merged.get(i)[0], merged.get(i)[1]);
      double headingOut =
          heading(merged.get(i)[0], merged.get(i)[1], merged.get(i + 1)[0], merged.get(i + 1)[1]);
      if (angleDelta(headingIn, headingOut) >= BEND_DEG) {
        bends++;
      }
    }
    return bends;
  }

  private static int sharpCorners(List<double[]> points) {
    if (points == null || points.size() < 3) {
      return 0;
    }
    List<double[]> merged = mergePolyline(points);
    int corners = 0;
    for (int i = 1; i < merged.size() - 1; i++) {
      double headingIn =
          heading(merged.get(i - 1)[0], merged.get(i - 1)[1], merged.get(i)[0], merged.get(i)[1]);
      double headingOut =
          heading(merged.get(i)[0], merged.get(i)[1], merged.get(i + 1)[0], merged.get(i + 1)[1]);
      if (angleDelta(headingIn, headingOut) + 1.0e-9 >= 90.0) {
        corners++;
      }
    }
    return corners;
  }

  private static List<double[]> longestTrackPolyline(List<RfMeasuredGeometry.Track> tracks) {
    Set<Integer> unused = new HashSet<>();
    for (int i = 0; i < tracks.size(); i++) {
      unused.add(i);
    }
    List<double[]> best = List.of();
    double bestLength = -1.0;
    while (!unused.isEmpty()) {
      int seed = unused.iterator().next();
      unused.remove(seed);
      RfMeasuredGeometry.Track first = tracks.get(seed);
      List<double[]> points = new ArrayList<>();
      points.add(new double[] {first.x1Mm(), first.y1Mm()});
      points.add(new double[] {first.x2Mm(), first.y2Mm()});
      boolean changed = true;
      while (changed) {
        changed = false;
        for (int index : new ArrayList<>(unused)) {
          RfMeasuredGeometry.Track track = tracks.get(index);
          double[] head = points.get(0);
          double[] tail = points.get(points.size() - 1);
          if (dist(tail[0], tail[1], track.x1Mm(), track.y1Mm()) <= CONTACT_MM) {
            points.add(new double[] {track.x2Mm(), track.y2Mm()});
          } else if (dist(tail[0], tail[1], track.x2Mm(), track.y2Mm()) <= CONTACT_MM) {
            points.add(new double[] {track.x1Mm(), track.y1Mm()});
          } else if (dist(head[0], head[1], track.x1Mm(), track.y1Mm()) <= CONTACT_MM) {
            points.add(0, new double[] {track.x2Mm(), track.y2Mm()});
          } else if (dist(head[0], head[1], track.x2Mm(), track.y2Mm()) <= CONTACT_MM) {
            points.add(0, new double[] {track.x1Mm(), track.y1Mm()});
          } else {
            continue;
          }
          unused.remove(index);
          changed = true;
        }
      }
      double length = 0.0;
      for (int i = 0; i < points.size() - 1; i++) {
        length +=
            dist(points.get(i)[0], points.get(i)[1], points.get(i + 1)[0], points.get(i + 1)[1]);
      }
      if (length > bestLength) {
        bestLength = length;
        best = points;
      }
    }
    return best;
  }

  private static boolean trackOnPath(RfMeasuredGeometry.Track track, List<double[]> points) {
    if (points.size() < 2) {
      return false;
    }
    double tolerance = 0.5 * track.widthMm() + CONTACT_MM;
    double midX = 0.5 * (track.x1Mm() + track.x2Mm());
    double midY = 0.5 * (track.y1Mm() + track.y2Mm());
    return distanceToPolyline(track.x1Mm(), track.y1Mm(), points) <= tolerance
        && distanceToPolyline(track.x2Mm(), track.y2Mm(), points) <= tolerance
        && distanceToPolyline(midX, midY, points) <= tolerance;
  }

  private static void fillReturnVias(
      Map<String, Double> inputs,
      RfMeasuredGeometry.Board board,
      List<RfMeasuredGeometry.Track> chainTracks) {
    if (chainTracks.isEmpty()) {
      return;
    }
    List<RfMeasuredGeometry.Via> groundVias = returnVias(board);
    if (groundVias.isEmpty()) {
      inputs.put("return_via_count", 0.0);
      return;
    }
    int count = 0;
    double minimum = Double.POSITIVE_INFINITY;
    for (RfMeasuredGeometry.Via via : groundVias) {
      double nearest = Double.POSITIVE_INFINITY;
      for (RfMeasuredGeometry.Track track : chainTracks) {
        nearest = Math.min(nearest, distanceToTrack(via.xMm(), via.yMm(), track));
      }
      if (nearest <= RETURN_VIA_RADIUS_MM) {
        count++;
      }
      minimum = Math.min(minimum, nearest);
    }
    inputs.put("return_via_count", (double) count);
    inputs.put("return_via_min_mm", minimum);
    double sum = 0.0;
    int samples = 0;
    for (RfMeasuredGeometry.Track track : chainTracks) {
      for (double[] sample : samplePoints(track)) {
        double nearest = Double.POSITIVE_INFINITY;
        for (RfMeasuredGeometry.Via via : groundVias) {
          nearest = Math.min(nearest, dist(sample[0], sample[1], via.xMm(), via.yMm()));
        }
        sum += nearest;
        samples++;
      }
    }
    inputs.put("return_via_mean_mm", sum / samples);
  }

  private static void fillGroundGap(
      Map<String, Double> inputs,
      RfMeasuredGeometry.Board board,
      List<RfMeasuredGeometry.Track> chainTracks) {
    if (chainTracks.isEmpty()) {
      return;
    }
    // Matches the v23 measurer: ground-gap copper is every power or ground zone and pad, plus the
    // return-via set.
    List<RfMeasuredGeometry.Zone> zones = new ArrayList<>();
    for (RfMeasuredGeometry.Zone zone : board.zones()) {
      if (!zone.keepout() && isPowerOrGround(zone.net()) && zone.outlineMm().size() >= 2) {
        zones.add(zone);
      }
    }
    List<RfMeasuredGeometry.Via> vias = returnVias(board);
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    for (RfMeasuredGeometry.Pad pad : board.pads()) {
      if (isPowerOrGround(pad.net())) {
        pads.add(pad);
      }
    }
    if (zones.isEmpty() && vias.isEmpty() && pads.isEmpty()) {
      return;
    }
    double minimum = Double.POSITIVE_INFINITY;
    double sum = 0.0;
    int samples = 0;
    for (RfMeasuredGeometry.Track track : chainTracks) {
      for (double[] sample : samplePoints(track)) {
        double nearest = Double.POSITIVE_INFINITY;
        for (RfMeasuredGeometry.Zone zone : zones) {
          nearest = Math.min(nearest, distanceToOutline(sample[0], sample[1], zone.outlineMm()));
        }
        for (RfMeasuredGeometry.Via via : vias) {
          nearest =
              Math.min(
                  nearest,
                  Math.max(
                      0.0, dist(sample[0], sample[1], via.xMm(), via.yMm()) - 0.5 * via.sizeMm()));
        }
        for (RfMeasuredGeometry.Pad pad : pads) {
          nearest =
              Math.min(
                  nearest,
                  Math.max(0.0, dist(sample[0], sample[1], pad.xMm(), pad.yMm()) - padRadius(pad)));
        }
        if (Double.isFinite(nearest)) {
          double gap = Math.max(0.0, nearest - 0.5 * track.widthMm());
          minimum = Math.min(minimum, gap);
          sum += gap;
          samples++;
        }
      }
    }
    if (samples > 0) {
      inputs.put("ground_gap_min_mm", minimum);
      inputs.put("ground_gap_mean_mm", sum / samples);
    }
  }

  private static double[][] samplePoints(RfMeasuredGeometry.Track track) {
    return new double[][] {
      {track.x1Mm(), track.y1Mm()},
      {0.5 * (track.x1Mm() + track.x2Mm()), 0.5 * (track.y1Mm() + track.y2Mm())},
      {track.x2Mm(), track.y2Mm()}
    };
  }

  private static boolean tracksTouchPad(
      RfMeasuredGeometry.Track track, RfMeasuredGeometry.Pad pad) {
    double limit =
        0.5 * Math.hypot(pad.sizeXMm(), pad.sizeYMm()) + 0.5 * track.widthMm() + CONTACT_MM;
    return distanceToTrack(pad.xMm(), pad.yMm(), track) <= limit;
  }

  private static boolean viaTouchesPad(RfMeasuredGeometry.Via via, RfMeasuredGeometry.Pad pad) {
    double limit = 0.5 * Math.hypot(pad.sizeXMm(), pad.sizeYMm()) + 0.5 * via.sizeMm() + CONTACT_MM;
    return dist(via.xMm(), via.yMm(), pad.xMm(), pad.yMm()) <= limit;
  }

  private static boolean viaTouchesTrack(
      RfMeasuredGeometry.Via via, RfMeasuredGeometry.Track track) {
    double limit = 0.5 * via.sizeMm() + 0.5 * track.widthMm() + CONTACT_MM;
    return distanceToTrack(via.xMm(), via.yMm(), track) <= limit;
  }

  private static List<RfMeasuredGeometry.Via> returnVias(RfMeasuredGeometry.Board board) {
    List<RfMeasuredGeometry.Via> named = new ArrayList<>();
    List<RfMeasuredGeometry.Via> power = new ArrayList<>();
    for (RfMeasuredGeometry.Via via : board.vias()) {
      if (isReturnViaNet(via.net())) {
        named.add(via);
      }
      if (isPowerOrGround(via.net())) {
        power.add(via);
      }
    }
    // Matches the v23 measurer: if no via name contains GND, every power via is a return via.
    return named.isEmpty() ? power : named;
  }

  /** Half the pad diagonal plus the 0.05 mm contact margin. Matches the v23 measurer. */
  private static double padRadius(RfMeasuredGeometry.Pad pad) {
    return 0.5 * Math.hypot(pad.sizeXMm(), pad.sizeYMm()) + CONTACT_MM;
  }

  private static double copperLength(List<RfMeasuredGeometry.Track> tracks) {
    double sum = 0.0;
    for (RfMeasuredGeometry.Track track : tracks) {
      sum += trackLength(track);
    }
    return sum;
  }

  static double trackLength(RfMeasuredGeometry.Track track) {
    // Matches the v23 measurer: an arc is the straight distance from start to end.
    return dist(track.x1Mm(), track.y1Mm(), track.x2Mm(), track.y2Mm());
  }

  private static double distanceToTrack(double x, double y, RfMeasuredGeometry.Track track) {
    // Matches the v23 measurer: arc distance is the distance to the start-end chord.
    return pointToSegment(x, y, track.x1Mm(), track.y1Mm(), track.x2Mm(), track.y2Mm());
  }

  private static double distanceToPolyline(double x, double y, List<double[]> points) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < points.size() - 1; i++) {
      best =
          Math.min(
              best,
              pointToSegment(
                  x,
                  y,
                  points.get(i)[0],
                  points.get(i)[1],
                  points.get(i + 1)[0],
                  points.get(i + 1)[1]));
    }
    return best;
  }

  private static double distanceToOutline(double x, double y, List<double[]> outline) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < outline.size(); i++) {
      double[] a = outline.get(i);
      double[] b = outline.get((i + 1) % outline.size());
      best = Math.min(best, pointToSegment(x, y, a[0], a[1], b[0], b[1]));
    }
    return pointInPolygon(x, y, outline) ? 0.0 : best;
  }

  private static boolean pointInPolygon(double x, double y, List<double[]> polygon) {
    if (polygon.size() < 3) {
      return false;
    }
    boolean inside = false;
    int j = polygon.size() - 1;
    for (int i = 0; i < polygon.size(); i++) {
      double yi = polygon.get(i)[1];
      double yj = polygon.get(j)[1];
      double xi = polygon.get(i)[0];
      double xj = polygon.get(j)[0];
      if ((yi > y) != (yj > y)
          && x < (xj - xi) * (y - yi) / ((yj - yi) == 0.0 ? 1.0e-18 : (yj - yi)) + xi) {
        inside = !inside;
      }
      j = i;
    }
    return inside;
  }

  private static double pointToSegment(
      double px, double py, double x1, double y1, double x2, double y2) {
    double vx = x2 - x1;
    double vy = y2 - y1;
    double length2 = vx * vx + vy * vy;
    if (length2 < 1.0e-18) {
      return dist(px, py, x1, y1);
    }
    double t = Math.max(0.0, Math.min(1.0, ((px - x1) * vx + (py - y1) * vy) / length2));
    return dist(px, py, x1 + t * vx, y1 + t * vy);
  }

  private static double heading(double x1, double y1, double x2, double y2) {
    return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1));
  }

  private static double angleDelta(double a, double b) {
    double delta = Math.abs(a - b) % 360.0;
    return delta <= 180.0 ? delta : 360.0 - delta;
  }

  private static double dist(double x1, double y1, double x2, double y2) {
    return Math.hypot(x1 - x2, y1 - y2);
  }

  /**
   * Joins connected straight segments that lie in line. Does not join across a pad, via or branch.
   */
  static RfMeasuredGeometry.Board joinStraightSegments(RfMeasuredGeometry.Board board) {
    if (board == null || board.tracks() == null) {
      return board;
    }
    List<RfMeasuredGeometry.Track> remaining = new ArrayList<>(board.tracks());
    List<RfMeasuredGeometry.Track> joined = new ArrayList<>();
    boolean changed = true;
    while (changed) {
      changed = false;
      outer:
      for (int i = 0; i < remaining.size(); i++) {
        RfMeasuredGeometry.Track left = remaining.get(i);
        if (left.midXMm() != null) {
          continue;
        }
        for (int j = i + 1; j < remaining.size(); j++) {
          RfMeasuredGeometry.Track right = remaining.get(j);
          RfMeasuredGeometry.Track merged = tryJoin(board, remaining, left, right);
          if (merged != null) {
            remaining.remove(j);
            remaining.remove(i);
            remaining.add(merged);
            changed = true;
            break outer;
          }
        }
      }
    }
    joined.addAll(remaining);
    return new RfMeasuredGeometry.Board(
        board.pads(), board.footprints(), joined, board.vias(), board.zones(), board.stackup());
  }

  private static RfMeasuredGeometry.Track tryJoin(
      RfMeasuredGeometry.Board board,
      List<RfMeasuredGeometry.Track> tracks,
      RfMeasuredGeometry.Track left,
      RfMeasuredGeometry.Track right) {
    if (right.midXMm() != null
        || !left.net().equals(right.net())
        || !left.layer().equals(right.layer())
        || Math.abs(left.widthMm() - right.widthMm()) > 1.0e-9) {
      return null;
    }
    double[][] ends = joinEnds(left, right);
    if (ends == null) {
      return null;
    }
    double jx = ends[1][0];
    double jy = ends[1][1];
    if (touchesPadOrVia(board, jx, jy) || degree(tracks, left.net(), left.layer(), jx, jy) != 2) {
      return null;
    }
    double headingLeft = heading(ends[0][0], ends[0][1], jx, jy);
    double headingRight = heading(jx, jy, ends[2][0], ends[2][1]);
    if (angleDelta(headingLeft, headingRight) > COLLINEAR_DEG) {
      return null;
    }
    return new RfMeasuredGeometry.Track(
        ends[0][0],
        ends[0][1],
        null,
        null,
        ends[2][0],
        ends[2][1],
        left.widthMm(),
        left.layer(),
        left.net());
  }

  private static double[][] joinEnds(
      RfMeasuredGeometry.Track left, RfMeasuredGeometry.Track right) {
    double[][] leftEnds = {
      {left.x1Mm(), left.y1Mm()},
      {left.x2Mm(), left.y2Mm()}
    };
    double[][] rightEnds = {
      {right.x1Mm(), right.y1Mm()},
      {right.x2Mm(), right.y2Mm()}
    };
    for (int i = 0; i < 2; i++) {
      for (int j = 0; j < 2; j++) {
        if (samePoint(leftEnds[i][0], leftEnds[i][1], rightEnds[j][0], rightEnds[j][1])) {
          double[] outerLeft = leftEnds[1 - i];
          double[] outerRight = rightEnds[1 - j];
          return new double[][] {outerLeft, leftEnds[i], outerRight};
        }
      }
    }
    return null;
  }

  private static boolean samePoint(double x1, double y1, double x2, double y2) {
    return dist(x1, y1, x2, y2) <= 1.0e-6;
  }

  private static int degree(
      List<RfMeasuredGeometry.Track> tracks, String net, String layer, double x, double y) {
    int count = 0;
    for (RfMeasuredGeometry.Track track : tracks) {
      if (!net.equals(track.net()) || !layer.equals(track.layer())) {
        continue;
      }
      if (samePoint(track.x1Mm(), track.y1Mm(), x, y)
          || samePoint(track.x2Mm(), track.y2Mm(), x, y)) {
        count++;
      }
    }
    return count;
  }

  private static boolean touchesPadOrVia(RfMeasuredGeometry.Board board, double x, double y) {
    for (RfMeasuredGeometry.Pad pad : board.pads()) {
      double radius = 0.5 * Math.hypot(pad.sizeXMm(), pad.sizeYMm()) + CONTACT_MM;
      if (dist(x, y, pad.xMm(), pad.yMm()) <= radius) {
        return true;
      }
    }
    for (RfMeasuredGeometry.Via via : board.vias()) {
      if (dist(x, y, via.xMm(), via.yMm()) <= 0.5 * via.sizeMm() + CONTACT_MM) {
        return true;
      }
    }
    return false;
  }
}
