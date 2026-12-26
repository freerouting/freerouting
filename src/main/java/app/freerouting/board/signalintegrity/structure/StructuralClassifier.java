package app.freerouting.board.signalintegrity.structure;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.PlaneFractureInfo;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ForeignViaPair;
import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;
import app.freerouting.board.signalintegrity.structure.StructuralContext.LayerTransitionEvent;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneCandidate;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneStatus;
import app.freerouting.board.signalintegrity.structure.StructuralContext.TraceTopologySummary;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaClassification;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaKind;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.Stoppable;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.Shape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

/**
 * Single-pass, deterministic, semantics-free Tier 1 structural classifier over a thread-confined
 * {@link BasicBoard}.
 *
 * <p>Builds an immutable {@link StructuralContext} containing reference-plane candidates, merged
 * antipad walls, net groupings (external hints plus geometry-only pairs/buses), via classifications
 * and dangling stubs, shared-span foreign via pairs, layer-transition events, and trace topology
 * summaries.
 *
 * <p><b>Thread safety:</b> Construct only on a thread-confined board copy (never concurrently with
 * mutations). The returned {@link StructuralContext} holds zero references to {@link BasicBoard} or
 * {@link Item} and is safe to share read-only across workers.
 */
public final class StructuralClassifier {

  private static final double PLANE_COVERAGE_CANDIDATE_THRESHOLD = 0.25;
  private static final double PLANE_MAX_TRACE_DENSITY_RATIO = 0.35;
  private static final double ACUTE_COS_THRESHOLD = Math.cos(Math.toRadians(45.0)) + 1e-6;
  private static final double NECK_DOWN_RATIO_THRESHOLD = 0.7;
  private static final double DEFAULT_PAIR_GAP_CV_MAX = 0.35;
  private static final double DEFAULT_PAIR_SKEW_RATIO_MAX = 0.15;
  private static final double DEFAULT_MIN_PARALLEL_OVERLAP_MM = 1.0;
  private static final double DEFAULT_FOREIGN_VIA_RADIUS_MM = 1.0;
  private static final double DEFAULT_STITCH_RADIUS_MM = 2.5;
  private static final double DEFAULT_ANTIPAD_FALLBACK_MM = 0.15;

  private StructuralClassifier() {}

  /**
   * Analyzes {@code board} with default geometry thresholds and lazy fracture-info evaluation.
   *
   * <p>When {@code evaluateFractureInfo} is {@code false}, {@code ConductionArea.getFractureInfo()}
   * is not triggered (avoiding ~6–8 MB fine-mask allocations on cache misses) and {@code
   * maxIslandCount} is recorded as {@code -1}.
   */
  public static StructuralContext analyze(
      BasicBoard board,
      NetGroupingPort netGroupingPort,
      Stoppable stoppable,
      boolean evaluateFractureInfo) {
    long startNanos = System.nanoTime();
    if (board == null) {
      throw new IllegalArgumentException("board must not be null");
    }
    NetGroupingPort grouping = netGroupingPort != null ? netGroupingPort : NetGroupingPort.NONE;
    int layerCount = Math.max(1, board.getLayerCount());
    double unitsPerMm = resolveUnitsPerMm(board);
    IntBox boardBox = resolveBoardBox(board);
    long boardSpanX = Math.max(1L, (long) boardBox.ur.x - boardBox.ll.x);
    long boardSpanY = Math.max(1L, (long) boardBox.ur.y - boardBox.ll.y);
    double boardArea = (double) boardSpanX * (double) boardSpanY;

    // 1. Collect traces, vias, pins, and pours in deterministic ID order.
    List<PolylineTrace> traces = new ArrayList<>();
    for (Trace t : board.getTraces()) {
      if (t instanceof PolylineTrace pt) {
        traces.add(pt);
      }
    }
    traces.sort(Comparator.comparingInt(Item::getId));

    List<Via> vias = new ArrayList<>(board.getVias());
    vias.sort(Comparator.comparingInt(Item::getId));

    List<Pin> pins = new ArrayList<>(board.getPins());
    pins.sort(Comparator.comparingInt(Item::getId));

    List<ConductionArea> pours = new ArrayList<>(board.getConductionAreas());
    pours.sort(Comparator.comparingInt(Item::getId));

    checkCancelled(stoppable);

    // 2. Trace topology + per-layer trace area + per-net trace lengths.
    double[] traceAreaByLayer = new double[layerCount];
    TreeMap<Integer, Double> netTraceLength = new TreeMap<>();
    List<Integer> danglingIds = new ArrayList<>();
    List<Integer> acuteTraceIds = new ArrayList<>();
    List<Integer> acuteCornerIndices = new ArrayList<>();
    List<Integer> neckDownIds = new ArrayList<>();
    TreeMap<Integer, Integer> netMaxHalfWidth = new TreeMap<>();
    TreeMap<Integer, Integer> netMinHalfWidth = new TreeMap<>();

    for (int i = 0, n = traces.size(); i < n; i++) {
      PolylineTrace trace = traces.get(i);
      int layer = clampLayer(trace.getLayer(), layerCount);
      int hw = trace.getHalfWidth();
      int netNo = primaryNet(trace);
      if (netNo > 0) {
        netMaxHalfWidth.merge(netNo, hw, Math::max);
        netMinHalfWidth.merge(netNo, hw, Math::min);
      }

      Polyline poly = trace.polyline();
      int corners = poly.cornerCount();
      if (corners >= 2) {
        double traceLen = 0.0;
        for (int c = 0; c < corners - 1; c++) {
          FloatPoint p0 = poly.corner(c).toFloat();
          FloatPoint p1 = poly.corner(c + 1).toFloat();
          double segLen = Math.hypot(p1.x - p0.x, p1.y - p0.y);
          traceLen += segLen;
          if (c > 0) {
            FloatPoint pPrev = poly.corner(c - 1).toFloat();
            if (isAcuteCorner(pPrev, p0, p1)) {
              acuteTraceIds.add(trace.getId());
              acuteCornerIndices.add(c);
            }
          }
        }
        traceAreaByLayer[layer] += traceLen * (2.0 * Math.max(1, hw));
        if (netNo > 0) {
          netTraceLength.merge(netNo, traceLen, Double::sum);
        }
      }

      if (!trace.isShoveFixed() && !trace.isUserFixed()) {
        Collection<Item> startContacts = trace.getNormalContacts(trace.firstCorner(), false);
        Collection<Item> endContacts = trace.getNormalContacts(trace.lastCorner(), false);
        if (startContacts.isEmpty() || endContacts.isEmpty()) {
          danglingIds.add(trace.getId());
        }
      }
    }

    for (int i = 0, n = traces.size(); i < n; i++) {
      PolylineTrace trace = traces.get(i);
      int netNo = primaryNet(trace);
      if (netNo > 0) {
        int maxHw = netMaxHalfWidth.getOrDefault(netNo, 0);
        if (maxHw > 0 && (double) trace.getHalfWidth() / maxHw < NECK_DOWN_RATIO_THRESHOLD) {
          neckDownIds.add(trace.getId());
        }
      }
    }

    checkCancelled(stoppable);

    // 3. Reference-plane candidate detection (semantics-free).
    PlaneCandidate[] planesByLayer =
        classifyPlanes(
            board, pours, layerCount, boardArea, traceAreaByLayer, evaluateFractureInfo, stoppable);

    // 4. Compact DrillSnapshot + 2D spatial grid bucket over vias & pins.
    int totalDrills = vias.size() + pins.size();
    long[] drillX = new long[totalDrills];
    long[] drillY = new long[totalDrills];
    int[] drillId = new int[totalDrills];
    int[] drillNet = new int[totalDrills];
    int[] drillFirst = new int[totalDrills];
    int[] drillLast = new int[totalDrills];
    double[] drillAntipad = new double[totalDrills];
    boolean[] drillIsVia = new boolean[totalDrills];
    double fallbackAntipad = Math.max(1.0, DEFAULT_ANTIPAD_FALLBACK_MM * unitsPerMm);

    int dIdx = 0;
    for (int i = 0, n = vias.size(); i < n; i++, dIdx++) {
      Via v = vias.get(i);
      Point center = v.getCenter();
      drillX[dIdx] =
          center.toFloat().x == Math.rint(center.toFloat().x)
              ? (long) center.toFloat().x
              : Math.round(center.toFloat().x);
      drillY[dIdx] =
          center.toFloat().y == Math.rint(center.toFloat().y)
              ? (long) center.toFloat().y
              : Math.round(center.toFloat().y);
      drillId[dIdx] = v.getId();
      drillNet[dIdx] = primaryNet(v);
      drillFirst[dIdx] = v.firstLayer();
      drillLast[dIdx] = v.lastLayer();
      drillAntipad[dIdx] = estimateAntipadRadius(v, fallbackAntipad);
      drillIsVia[dIdx] = true;
    }
    for (int i = 0, n = pins.size(); i < n; i++, dIdx++) {
      Pin p = pins.get(i);
      Point center = p.getCenter();
      drillX[dIdx] = Math.round(center.toFloat().x);
      drillY[dIdx] = Math.round(center.toFloat().y);
      drillId[dIdx] = p.getId();
      drillNet[dIdx] = primaryNet(p);
      drillFirst[dIdx] = p.firstLayer();
      drillLast[dIdx] = p.lastLayer();
      drillAntipad[dIdx] = estimateAntipadRadius(p, fallbackAntipad);
      drillIsVia[dIdx] = false;
    }

    double bucketCell =
        Math.max(
            1.0, Math.max(DEFAULT_FOREIGN_VIA_RADIUS_MM, DEFAULT_STITCH_RADIUS_MM) * unitsPerMm);
    DrillSpatialIndex drillIndex =
        new DrillSpatialIndex(
            drillX, drillY, boardBox.ll.x, boardBox.ll.y, boardBox.ur.x, boardBox.ur.y, bucketCell);

    checkCancelled(stoppable);

    // 5. Merged antipad walls on pour-bearing layers (union-find over overlapping drill antipads).
    AntipadWall[] antipadWalls =
        extractAntipadWalls(
            planesByLayer,
            layerCount,
            drillX,
            drillY,
            drillId,
            drillFirst,
            drillLast,
            drillAntipad,
            drillIndex,
            totalDrills,
            stoppable);

    checkCancelled(stoppable);

    // 6. Via classifications, stubs, stacked/staggered chains, foreign pairs, stitching vias.
    int[] viaChains =
        computeViaChains(vias, drillX, drillY, drillNet, drillFirst, drillLast, drillIndex);
    double foreignRadius = DEFAULT_FOREIGN_VIA_RADIUS_MM * unitsPerMm;
    double stitchRadius = DEFAULT_STITCH_RADIUS_MM * unitsPerMm;
    int[] scratchNeighbors = new int[Math.max(16, Math.min(totalDrills, 512))];

    ViaClassification[] viaClasses = new ViaClassification[vias.size()];
    List<ForeignViaPair> foreignPairs = new ArrayList<>();
    List<LayerTransitionEvent> transitions = new ArrayList<>();

    for (int i = 0, nv = vias.size(); i < nv; i++) {
      Via v = vias.get(i);
      int first = drillFirst[i];
      int last = drillLast[i];
      int netNo = drillNet[i];
      ViaKind kind = classifyViaKind(first, last, layerCount);

      int minActive = -1;
      int maxActive = -1;
      for (int l = first; l <= last; l++) {
        if (v.isConnectedOnLayer(l)) {
          if (minActive < 0) {
            minActive = l;
          }
          maxActive = l;
        }
      }
      if (minActive < 0) {
        minActive = first;
        maxActive = first;
      }
      int upperStub = Math.max(0, minActive - first);
      int lowerStub = Math.max(0, last - maxActive);
      Double stubMm = computeStubLengthMm(board, first, last, minActive, maxActive);

      // Nearest same-net stitching via + shared-span distinct-net foreign via pairs.
      int bestStitchId = -1;
      double bestStitchDist = Double.POSITIVE_INFINITY;
      int found =
          drillIndex.queryRadius(
              drillX[i], drillY[i], Math.max(foreignRadius, stitchRadius), scratchNeighbors);
      for (int k = 0; k < found; k++) {
        int j = scratchNeighbors[k];
        if (j == i || !drillIsVia[j]) {
          continue;
        }
        double dist = Math.hypot((double) drillX[j] - drillX[i], (double) drillY[j] - drillY[i]);
        int ovStart = Math.max(first, drillFirst[j]);
        int ovEnd = Math.min(last, drillLast[j]);
        if (drillNet[j] == netNo && netNo > 0 && dist <= stitchRadius && dist < bestStitchDist) {
          bestStitchDist = dist;
          bestStitchId = drillId[j];
        } else if (j > i && drillNet[j] != netNo && ovStart <= ovEnd && dist <= foreignRadius) {
          foreignPairs.add(
              new ForeignViaPair(drillId[i], drillId[j], netNo, drillNet[j], ovStart, ovEnd, dist));
        }
      }

      viaClasses[i] =
          new ViaClassification(
              drillId[i],
              kind,
              netNo,
              first,
              last,
              minActive,
              maxActive,
              upperStub,
              lowerStub,
              stubMm,
              viaChains[i],
              bestStitchId,
              bestStitchId >= 0 ? bestStitchDist : -1.0);

      if (minActive != maxActive) {
        boolean crossPlane = false;
        for (int l = minActive; l < maxActive; l++) {
          if (isRefPlane(planesByLayer, l) != isRefPlane(planesByLayer, l + 1)) {
            crossPlane = true;
            break;
          }
        }
        if (crossPlane) {
          transitions.add(
              new LayerTransitionEvent(
                  drillId[i],
                  netNo,
                  minActive,
                  maxActive,
                  bestStitchId,
                  bestStitchId >= 0 ? bestStitchDist : -1.0,
                  bestStitchId >= 0 && bestStitchDist <= stitchRadius));
        }
      }
    }

    foreignPairs.sort(
        Comparator.comparingInt(ForeignViaPair::firstViaId)
            .thenComparingInt(ForeignViaPair::secondViaId));
    checkCancelled(stoppable);

    // 7. Net grouping (external neutral hints + pure-geometry parallel pair/bus detector).
    int[] parallelSpanCounter = new int[1];
    NetGroupClassification[] netGroups =
        classifyNetGroups(
            traces, netTraceLength, grouping, unitsPerMm, parallelSpanCounter, stoppable);

    TraceTopologySummary topology =
        new TraceTopologySummary(
            toIntArray(danglingIds),
            toIntArray(acuteTraceIds),
            toIntArray(acuteCornerIndices),
            toIntArray(neckDownIds),
            parallelSpanCounter[0]);

    return new StructuralContext(
        board.getRevision(),
        System.nanoTime() - startNanos,
        planesByLayer,
        antipadWalls,
        netGroups,
        viaClasses,
        foreignPairs.toArray(new ForeignViaPair[0]),
        transitions.toArray(new LayerTransitionEvent[0]),
        topology);
  }

  private static PlaneCandidate[] classifyPlanes(
      BasicBoard board,
      List<ConductionArea> pours,
      int layerCount,
      double boardArea,
      double[] traceAreaByLayer,
      boolean evaluateFractureInfo,
      Stoppable stoppable) {
    PlaneCandidate[] result = new PlaneCandidate[layerCount];
    double[] pourArea = new double[layerCount];
    int[] pourCount = new int[layerCount];
    int[] maxIslands = new int[layerCount];
    Arrays.fill(maxIslands, -1);

    for (int i = 0, n = pours.size(); i < n; i++) {
      checkCancelled(stoppable);
      ConductionArea ca = pours.get(i);
      int layer = clampLayer(ca.getLayer(), layerCount);
      pourCount[layer]++;
      pourArea[layer] += estimatePourArea(ca);
      if (evaluateFractureInfo) {
        PlaneFractureInfo info = ca.getFractureInfo();
        if (info != null) {
          maxIslands[layer] = Math.max(maxIslands[layer], info.islandCount());
        }
      }
    }

    for (int l = 0; l < layerCount; l++) {
      double traceDensity = boardArea > 0.0 ? Math.min(1.0, traceAreaByLayer[l] / boardArea) : 0.0;
      if (pourCount[l] == 0) {
        result[l] = new PlaneCandidate(l, PlaneStatus.NONE, 0.0, traceDensity, 0, -1, 0.0);
        continue;
      }
      double coverage = boardArea > 0.0 ? Math.min(1.0, pourArea[l] / boardArea) : 0.0;
      boolean fractured = maxIslands[l] > 1;
      PlaneStatus status;
      double confidence;
      if (coverage >= PLANE_COVERAGE_CANDIDATE_THRESHOLD
          && traceDensity <= PLANE_MAX_TRACE_DENSITY_RATIO) {
        status = fractured ? PlaneStatus.SPLIT_CANDIDATE : PlaneStatus.CANDIDATE;
        confidence = Math.max(0.0, Math.min(1.0, coverage * (1.0 - traceDensity)));
      } else {
        status = PlaneStatus.UNKNOWN;
        confidence = Math.max(0.0, Math.min(1.0, coverage * 0.5));
      }
      result[l] =
          new PlaneCandidate(
              l, status, coverage, traceDensity, pourCount[l], maxIslands[l], confidence);
    }
    return result;
  }

  private static double estimatePourArea(ConductionArea ca) {
    Area area = ca.getArea();
    if (area == null || area.isEmpty()) {
      return 0.0;
    }
    double outer = boxArea(area.boundingBox());
    double holes = 0.0;
    Shape[] holeArr = area.getHoles();
    if (holeArr != null) {
      for (Shape h : holeArr) {
        if (h != null) {
          holes += boxArea(h.boundingBox());
        }
      }
    }
    return Math.max(0.0, outer - holes);
  }

  private static double boxArea(IntBox box) {
    if (box == null || box.isEmpty()) {
      return 0.0;
    }
    double w = Math.max(0.0, (double) box.ur.x - box.ll.x);
    double h = Math.max(0.0, (double) box.ur.y - box.ll.y);
    return w * h;
  }

  private static AntipadWall[] extractAntipadWalls(
      PlaneCandidate[] planes,
      int layerCount,
      long[] drillX,
      long[] drillY,
      int[] drillId,
      int[] drillFirst,
      int[] drillLast,
      double[] drillAntipad,
      DrillSpatialIndex index,
      int totalDrills,
      Stoppable stoppable) {
    if (totalDrills == 0) {
      return new AntipadWall[0];
    }
    List<AntipadWall> walls = new ArrayList<>();
    int[] parent = new int[totalDrills];
    int[] rank = new int[totalDrills];
    int[] scratch = new int[Math.max(16, Math.min(totalDrills, 256))];
    int clusterId = 0;

    for (int l = 0; l < layerCount; l++) {
      if (planes[l].pourCount() == 0) {
        continue;
      }
      checkCancelled(stoppable);
      for (int i = 0; i < totalDrills; i++) {
        parent[i] = i;
        rank[i] = 0;
      }
      for (int i = 0; i < totalDrills; i++) {
        if (drillFirst[i] > l || drillLast[i] < l) {
          continue;
        }
        double ri = drillAntipad[i];
        int found = index.queryRadius(drillX[i], drillY[i], ri * 2.5, scratch);
        for (int k = 0; k < found; k++) {
          int j = scratch[k];
          if (j <= i || drillFirst[j] > l || drillLast[j] < l) {
            continue;
          }
          double dist = Math.hypot((double) drillX[j] - drillX[i], (double) drillY[j] - drillY[i]);
          if (dist <= ri + drillAntipad[j]) {
            union(parent, rank, i, j);
          }
        }
      }

      TreeMap<Integer, List<Integer>> clusters = new TreeMap<>();
      for (int i = 0; i < totalDrills; i++) {
        if (drillFirst[i] > l || drillLast[i] < l) {
          continue;
        }
        int root = find(parent, i);
        clusters.computeIfAbsent(root, _ -> new ArrayList<>()).add(i);
      }
      for (List<Integer> members : clusters.values()) {
        if (members.size() < 2) {
          continue;
        }
        int[] ids = new int[members.size()];
        long minX = Long.MAX_VALUE;
        long minY = Long.MAX_VALUE;
        long maxX = Long.MIN_VALUE;
        long maxY = Long.MIN_VALUE;
        for (int m = 0; m < members.size(); m++) {
          int idx = members.get(m);
          ids[m] = drillId[idx];
          long r = (long) Math.ceil(drillAntipad[idx]);
          minX = Math.min(minX, drillX[idx] - r);
          minY = Math.min(minY, drillY[idx] - r);
          maxX = Math.max(maxX, drillX[idx] + r);
          maxY = Math.max(maxY, drillY[idx] + r);
        }
        Arrays.sort(ids);
        walls.add(new AntipadWall(l, clusterId++, ids, minX, minY, maxX, maxY, ids.length));
      }
    }
    return walls.toArray(new AntipadWall[0]);
  }

  private static int[] computeViaChains(
      List<Via> vias,
      long[] drillX,
      long[] drillY,
      int[] drillNet,
      int[] drillFirst,
      int[] drillLast,
      DrillSpatialIndex index) {
    int n = vias.size();
    int[] parent = new int[n];
    int[] rank = new int[n];
    for (int i = 0; i < n; i++) {
      parent[i] = i;
    }
    int[] scratch = new int[Math.max(16, Math.min(n, 64))];
    for (int i = 0; i < n; i++) {
      int found = index.queryRadius(drillX[i], drillY[i], 1.0, scratch);
      for (int k = 0; k < found; k++) {
        int j = scratch[k];
        if (j <= i || j >= n || drillNet[j] != drillNet[i]) {
          continue;
        }
        if (drillX[i] == drillX[j]
            && drillY[i] == drillY[j]
            && (drillLast[i] == drillFirst[j] || drillLast[j] == drillFirst[i])) {
          union(parent, rank, i, j);
        }
      }
    }
    int[] chains = new int[n];
    TreeMap<Integer, Integer> rootToChain = new TreeMap<>();
    int nextChain = 0;
    for (int i = 0; i < n; i++) {
      int root = find(parent, i);
      chains[i] = rootToChain.computeIfAbsent(root, _ -> nextChain + rootToChain.size());
    }
    return chains;
  }

  private static NetGroupClassification[] classifyNetGroups(
      List<PolylineTrace> traces,
      TreeMap<Integer, Double> netTraceLength,
      NetGroupingPort grouping,
      double unitsPerMm,
      int[] parallelSpanCounter,
      Stoppable stoppable) {
    List<NetGroupClassification> groups = new ArrayList<>();
    TreeMap<Integer, List<Integer>> hinted = new TreeMap<>();
    for (int netNo : netTraceLength.keySet()) {
      int gid = grouping.groupIdForNet(netNo);
      if (gid > 0) {
        hinted.computeIfAbsent(gid, _ -> new ArrayList<>()).add(netNo);
      }
    }

    int nextGroupId = 1;
    boolean[] assigned = new boolean[netTraceLength.isEmpty() ? 1 : netTraceLength.lastKey() + 1];
    for (List<Integer> members : hinted.values()) {
      if (members.size() >= 2) {
        int[] nets = toIntArray(members);
        Arrays.sort(nets);
        double skew = computeSkewRatio(nets, netTraceLength);
        groups.add(
            new NetGroupClassification(
                nextGroupId++, GroupKind.CONFIRMED_HINT, nets, 0.0, 0.0, 0.0, skew));
        for (int net : nets) {
          if (net >= 0 && net < assigned.length) {
            assigned[net] = true;
          }
        }
      }
    }

    // Geometry-only parallel segment scan partitioned by layer & sorted by minX (sweep-line).
    record SegInfo(
        int layer,
        int netNo,
        int hw,
        double x1,
        double y1,
        double x2,
        double y2,
        double minX,
        double maxX) {}
    List<SegInfo> segs = new ArrayList<>();
    for (PolylineTrace trace : traces) {
      int netNo = primaryNet(trace);
      if (netNo <= 0 || (netNo < assigned.length && assigned[netNo])) {
        continue;
      }
      Polyline poly = trace.polyline();
      for (int c = 0, cn = poly.cornerCount() - 1; c < cn; c++) {
        FloatPoint p1 = poly.corner(c).toFloat();
        FloatPoint p2 = poly.corner(c + 1).toFloat();
        if (Math.hypot(p2.x - p1.x, p2.y - p1.y) < 1.0) {
          continue;
        }
        segs.add(
            new SegInfo(
                trace.getLayer(),
                netNo,
                trace.getHalfWidth(),
                p1.x,
                p1.y,
                p2.x,
                p2.y,
                Math.min(p1.x, p2.x),
                Math.max(p1.x, p2.x)));
      }
    }
    segs.sort(
        Comparator.comparingInt(SegInfo::layer)
            .thenComparingDouble(SegInfo::minX)
            .thenComparingInt(SegInfo::netNo));

    double maxCoupleGap = Math.max(1.0, 1.0 * unitsPerMm);
    double minOverlap = Math.max(1.0, DEFAULT_MIN_PARALLEL_OVERLAP_MM * unitsPerMm);
    TreeMap<Long, double[]> pairStats = new TreeMap<>(); // [overlap, sumGap, sumGapSq, count]

    for (int i = 0, n = segs.size(); i < n; i++) {
      if ((i & 255) == 0) {
        checkCancelled(stoppable);
      }
      SegInfo a = segs.get(i);
      double aLen = Math.hypot(a.x2 - a.x1, a.y2 - a.y1);
      double ux = (a.x2 - a.x1) / aLen;
      double uy = (a.y2 - a.y1) / aLen;
      for (int j = i + 1; j < n; j++) {
        SegInfo b = segs.get(j);
        if (b.layer != a.layer || b.minX > a.maxX + maxCoupleGap) {
          break;
        }
        if (b.netNo == a.netNo) {
          continue;
        }
        double bLen = Math.hypot(b.x2 - b.x1, b.y2 - b.y1);
        double vx = (b.x2 - b.x1) / bLen;
        double vy = (b.y2 - b.y1) / bLen;
        if (Math.abs(ux * vx + uy * vy) < 0.9) {
          continue;
        }
        double p1 = (b.x1 - a.x1) * ux + (b.y1 - a.y1) * uy;
        double p2 = (b.x2 - a.x1) * ux + (b.y2 - a.y1) * uy;
        double overlap = Math.min(aLen, Math.max(p1, p2)) - Math.max(0.0, Math.min(p1, p2));
        if (overlap <= 0.0) {
          continue;
        }
        double perpDist = Math.abs((b.x1 - a.x1) * (-uy) + (b.y1 - a.y1) * ux);
        double gap = Math.max(0.0, perpDist - a.hw - b.hw);
        if (gap > maxCoupleGap) {
          continue;
        }
        parallelSpanCounter[0]++;
        int nLo = Math.min(a.netNo, b.netNo);
        int nHi = Math.max(a.netNo, b.netNo);
        long key = (((long) nLo) << 32) | (nHi & 0xFFFFFFFFL);
        double[] st = pairStats.computeIfAbsent(key, _ -> new double[4]);
        st[0] += overlap;
        st[1] += gap;
        st[2] += gap * gap;
        st[3] += 1.0;
      }
    }

    // Union-find connected components of strongly coupled nets to separate pairs from >=3-net
    // buses.
    TreeMap<Integer, List<Integer>> adj = new TreeMap<>();
    for (var entry : pairStats.entrySet()) {
      double[] st = entry.getValue();
      if (st[0] < minOverlap) {
        continue;
      }
      int nLo = (int) (entry.getKey() >>> 32);
      int nHi = (int) (entry.getKey() & 0xFFFFFFFFL);
      adj.computeIfAbsent(nLo, _ -> new ArrayList<>()).add(nHi);
      adj.computeIfAbsent(nHi, _ -> new ArrayList<>()).add(nLo);
    }

    TreeMap<Integer, Boolean> visited = new TreeMap<>();
    for (int start : adj.keySet()) {
      if (Boolean.TRUE.equals(visited.get(start))) {
        continue;
      }
      List<Integer> comp = new ArrayList<>();
      List<Integer> stack = new ArrayList<>();
      stack.add(start);
      visited.put(start, true);
      while (!stack.isEmpty()) {
        int curr = stack.removeLast();
        comp.add(curr);
        for (int nxt : adj.getOrDefault(curr, List.of())) {
          if (!Boolean.TRUE.equals(visited.get(nxt))) {
            visited.put(nxt, true);
            stack.add(nxt);
          }
        }
      }
      int[] nets = toIntArray(comp);
      Arrays.sort(nets);
      double skew = computeSkewRatio(nets, netTraceLength);
      if (nets.length == 2) {
        long key = (((long) nets[0]) << 32) | (nets[1] & 0xFFFFFFFFL);
        double[] st = pairStats.get(key);
        double meanGap = st[1] / st[3];
        double variance = Math.max(0.0, (st[2] / st[3]) - (meanGap * meanGap));
        double cv = meanGap > 1e-6 ? Math.sqrt(variance) / meanGap : 0.0;
        GroupKind kind =
            (cv <= DEFAULT_PAIR_GAP_CV_MAX && skew <= DEFAULT_PAIR_SKEW_RATIO_MAX)
                ? GroupKind.GEOMETRY_PAIR_CANDIDATE
                : GroupKind.PARALLEL_BUS;
        groups.add(new NetGroupClassification(nextGroupId++, kind, nets, meanGap, cv, st[0], skew));
      } else {
        groups.add(
            new NetGroupClassification(
                nextGroupId++, GroupKind.PARALLEL_BUS, nets, 0.0, 0.0, 0.0, skew));
      }
    }

    return groups.toArray(new NetGroupClassification[0]);
  }

  private static double computeSkewRatio(int[] nets, TreeMap<Integer, Double> netTraceLength) {
    double min = Double.POSITIVE_INFINITY;
    double max = 0.0;
    for (int n : nets) {
      double len = netTraceLength.getOrDefault(n, 0.0);
      if (len < min) {
        min = len;
      }
      if (len > max) {
        max = len;
      }
    }
    return max > 0.0 ? (max - min) / max : 0.0;
  }

  private static boolean isAcuteCorner(FloatPoint prev, FloatPoint curr, FloatPoint next) {
    double ux = prev.x - curr.x;
    double uy = prev.y - curr.y;
    double vx = next.x - curr.x;
    double vy = next.y - curr.y;
    double lu = Math.hypot(ux, uy);
    double lv = Math.hypot(vx, vy);
    if (lu < 1.0 || lv < 1.0) {
      return false;
    }
    double cos = (ux * vx + uy * vy) / (lu * lv);
    return cos > ACUTE_COS_THRESHOLD;
  }

  private static ViaKind classifyViaKind(int first, int last, int layerCount) {
    if (layerCount <= 1 || (first == 0 && last == layerCount - 1)) {
      return ViaKind.THROUGH_HOLE;
    }
    if (last - first == 1) {
      return ViaKind.MICROVIA;
    }
    if (first == 0 || last == layerCount - 1) {
      return ViaKind.BLIND;
    }
    return ViaKind.BURIED;
  }

  private static Double computeStubLengthMm(
      BasicBoard board, int first, int last, int minActive, int maxActive) {
    if (board.layerStructure == null) {
      return null;
    }
    Double upperZ = board.layerStructure.getLayerZMm(first);
    Double minActZ = board.layerStructure.getLayerZMm(minActive);
    Double maxActZ = board.layerStructure.getLayerZMm(maxActive);
    Double lowerZ = board.layerStructure.getLayerZMm(last);
    if (upperZ == null || minActZ == null || maxActZ == null || lowerZ == null) {
      return null;
    }
    return Math.abs(minActZ - upperZ) + Math.abs(lowerZ - maxActZ);
  }

  private static double estimateAntipadRadius(DrillItem item, double fallback) {
    Padstack ps = item.getPadstack();
    if (ps != null) {
      double dr = ps.getDrillRadius();
      if (Double.isFinite(dr) && dr > 0.0) {
        return dr + fallback;
      }
    }
    IntBox box = item.boundingBox();
    if (box != null && !box.isEmpty()) {
      double w = Math.max(0.0, (double) box.ur.x - box.ll.x);
      double h = Math.max(0.0, (double) box.ur.y - box.ll.y);
      return Math.max(fallback, 0.5 * Math.max(w, h));
    }
    return fallback;
  }

  private static boolean isRefPlane(PlaneCandidate[] planes, int layer) {
    if (layer < 0 || layer >= planes.length) {
      return false;
    }
    return planes[layer].status() == PlaneStatus.CANDIDATE
        || planes[layer].status() == PlaneStatus.SPLIT_CANDIDATE;
  }

  private static double resolveUnitsPerMm(BasicBoard board) {
    double u = board.communication != null ? board.communication.getResolution(Unit.MM) : 1.0;
    return (Double.isFinite(u) && u > 0.0) ? u : 1.0;
  }

  private static IntBox resolveBoardBox(BasicBoard board) {
    IntBox b = board.getBoundingBox();
    if (b != null && !b.isEmpty()) {
      return b;
    }
    BoardOutline o = board.getOutline();
    if (o != null) {
      IntBox ob = o.boundingBox();
      if (ob != null && !ob.isEmpty()) {
        return ob;
      }
    }
    return new IntBox(0, 0, 1, 1);
  }

  private static int primaryNet(Item item) {
    return item.netCount() > 0 ? item.getNetNumber(0) : 0;
  }

  private static int clampLayer(int layer, int layerCount) {
    return Math.max(0, Math.min(layer, layerCount - 1));
  }

  private static int find(int[] parent, int x) {
    while (parent[x] != x) {
      parent[x] = parent[parent[x]];
      x = parent[x];
    }
    return x;
  }

  private static void union(int[] parent, int[] rank, int a, int b) {
    int ra = find(parent, a);
    int rb = find(parent, b);
    if (ra == rb) {
      return;
    }
    if (rank[ra] < rank[rb]) {
      parent[ra] = rb;
    } else if (rank[ra] > rank[rb]) {
      parent[rb] = ra;
    } else {
      parent[rb] = ra;
      rank[ra]++;
    }
  }

  private static int[] toIntArray(List<Integer> list) {
    int[] arr = new int[list.size()];
    for (int i = 0; i < arr.length; i++) {
      arr[i] = list.get(i);
    }
    return arr;
  }

  private static void checkCancelled(Stoppable stoppable) {
    if (Thread.currentThread().isInterrupted()
        || (stoppable != null && stoppable.isStopRequested())) {
      throw new IllegalStateException("Structural classification cancelled");
    }
  }
}
