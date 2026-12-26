package app.freerouting.board.signalintegrity.models;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.model.LayerSpec;
import app.freerouting.board.signalintegrity.model.LayerStackup;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CopperDensityField;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CouplingScore;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CrossSectionResult;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DiscontinuityReport;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ReturnPathRisk;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ViaParasiticModel;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ForeignViaPair;
import app.freerouting.board.signalintegrity.structure.StructuralContext.LayerTransitionEvent;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneCandidate;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneStatus;
import app.freerouting.board.signalintegrity.structure.StructuralContext.TraceTopologySummary;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaClassification;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.Stoppable;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Polyline;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Single-pass, deterministic, null-guarded Tier 2 field and parasitic model evaluator.
 *
 * <p>Consumes a {@link BasicBoard}, Tier 1 {@link StructuralContext}, and optional {@link
 * LayerStackup} without retaining references to mutable board objects, running DRC passes, or
 * mutating copper.
 */
public final class ParasiticModelEngine {

  private static final double DEFAULT_FALLBACK_ER = 4.0;
  private static final double NOMINAL_VIA_NH_PER_MM = 0.8;
  private static final double BROADSIDECROSS_DECAY = 0.6;

  /** Hard cap on emitted coupling records in {@code minX}-sorted order. */
  public static final int MAX_COUPLING_RECORDS = 4096;

  private ParasiticModelEngine() {}

  /**
   * Evaluates Tier 2 field, coupling, return-path, via/stub, discontinuity, and copper-density
   * models. Safely returns {@link ParasiticSummary#unavailable()} when {@code board} or {@code
   * context} is {@code null}.
   */
  public static ParasiticSummary analyze(
      BasicBoard board, StructuralContext context, LayerStackup stackup, Stoppable stoppable) {
    long startNanos = System.nanoTime();
    if (board == null || context == null) {
      return ParasiticSummary.unavailable();
    }

    int layerCount = Math.max(1, board.getLayerCount());
    double unitsPerMm = resolveUnitsPerMm(board);
    boolean hasCompleteDielectric = stackup != null && stackup.hasCompleteDielectric();
    boolean hasCompleteZ = stackup != null && stackup.hasCompleteZ();
    DataFidelity overallFidelity =
        (hasCompleteDielectric && hasCompleteZ)
            ? DataFidelity.CALIBRATED
            : DataFidelity.RELATIVE_FALLBACK;

    checkCancelled(stoppable);

    // 1. Bounded per-layer copper area-fraction density field (independent of BoardFieldContext).
    CopperDensityField densityField = buildCopperDensityField(board, layerCount);
    checkCancelled(stoppable);

    // 2. Return-path risks from Tier 1 split planes, antipad walls, and missing stitching vias.
    ReturnPathRisk[] returnRisks = evaluateReturnPathRisks(context);

    // 3. Via & stub parasitic models (physical nH / GHz only when calibrated Z + er are present).
    ViaParasiticModel[] viaModels = evaluateViaModels(context, stackup);
    checkCancelled(stoppable);

    // 4. Trace discontinuity reports from TraceTopologySummary.
    DiscontinuityReport[] discontinuities = evaluateDiscontinuities(context.topology());

    // 5. Height-aware edge & broadside coupling scores (spatially bounded).
    CouplingScore[] couplings = evaluateCouplings(board, context, stackup, unitsPerMm, stoppable);

    return new ParasiticSummary(
        context.boardRevisionAtBuild(),
        System.nanoTime() - startNanos,
        overallFidelity,
        couplings,
        returnRisks,
        viaModels,
        discontinuities,
        densityField);
  }

  private static CopperDensityField buildCopperDensityField(BasicBoard board, int layerCount) {
    IntBox box = resolveBoardBox(board);
    long spanX = Math.max(1L, (long) box.ur.x - box.ll.x);
    long spanY = Math.max(1L, (long) box.ur.y - box.ll.y);
    int gridW = CopperDensityField.MAX_CELLS_PER_AXIS;
    int gridH = CopperDensityField.MAX_CELLS_PER_AXIS;
    double cellW = Math.max(1.0, (double) spanX / gridW);
    double cellH = Math.max(1.0, (double) spanY / gridH);
    double cellArea = cellW * cellH;
    int cellsPerLayer = gridW * gridH;
    float[] density = new float[layerCount * cellsPerLayer];

    for (Trace t : board.getTraces()) {
      if (!(t instanceof PolylineTrace pt)) {
        continue;
      }
      int layer = clampLayer(pt.getLayer(), layerCount);
      int base = layer * cellsPerLayer;
      double width = Math.max(1.0, 2.0 * pt.getHalfWidth());
      Polyline poly = pt.polyline();
      for (int c = 0, cn = poly.cornerCount() - 1; c < cn; c++) {
        FloatPoint p1 = poly.corner(c).toFloat();
        FloatPoint p2 = poly.corner(c + 1).toFloat();
        double segLen = Math.hypot(p2.x - p1.x, p2.y - p1.y);
        if (segLen < 1.0) {
          continue;
        }
        int cx1 = toCell(p1.x, box.ll.x, cellW, gridW);
        int cy1 = toCell(p1.y, box.ll.y, cellH, gridH);
        int cx2 = toCell(p2.x, box.ll.x, cellW, gridW);
        int cy2 = toCell(p2.y, box.ll.y, cellH, gridH);
        int steps = Math.max(1, Math.max(Math.abs(cx2 - cx1), Math.abs(cy2 - cy1)));
        float add = (float) Math.min(1.0, ((segLen / (steps + 1)) * width) / cellArea);
        for (int s = 0; s <= steps; s++) {
          double u = (double) s / steps;
          int cx = Math.max(0, Math.min(gridW - 1, (int) Math.round(cx1 + u * (cx2 - cx1))));
          int cy = Math.max(0, Math.min(gridH - 1, (int) Math.round(cy1 + u * (cy2 - cy1))));
          int idx = base + (cy * gridW) + cx;
          density[idx] = Math.min(1.0f, density[idx] + add);
        }
      }
    }

    for (ConductionArea ca : board.getConductionAreas()) {
      IntBox ab = ca.boundingBox();
      if (ab == null || ab.isEmpty()) {
        continue;
      }
      int layer = clampLayer(ca.getLayer(), layerCount);
      int base = layer * cellsPerLayer;
      int x0 = toCell(ab.ll.x, box.ll.x, cellW, gridW);
      int x1 = toCell(ab.ur.x, box.ll.x, cellW, gridW);
      int y0 = toCell(ab.ll.y, box.ll.y, cellH, gridH);
      int y1 = toCell(ab.ur.y, box.ll.y, cellH, gridH);
      for (int y = y0; y <= y1; y++) {
        int row = base + (y * gridW);
        for (int x = x0; x <= x1; x++) {
          density[row + x] = 1.0f;
        }
      }
    }

    double[] avgByLayer = new double[layerCount];
    double minLayerDensity = Double.POSITIVE_INFINITY;
    double maxLayerDensity = 0.0;
    for (int l = 0; l < layerCount; l++) {
      int base = l * cellsPerLayer;
      double sum = 0.0;
      for (int i = 0; i < cellsPerLayer; i++) {
        sum += density[base + i];
      }
      double avg = sum / cellsPerLayer;
      avgByLayer[l] = avg;
      minLayerDensity = Math.min(minLayerDensity, avg);
      maxLayerDensity = Math.max(maxLayerDensity, avg);
    }
    if (!Double.isFinite(minLayerDensity)) {
      minLayerDensity = 0.0;
    }
    // Compare symmetric mirror pairs (l vs. layerCount - 1 - l) so balanced 4+ layer stackups
    // (signal / GND / PWR / signal) do not falsely score as maximum warpage imbalance.
    double imbalance = 0.0;
    int half = layerCount / 2;
    for (int l = 0; l < half; l++) {
      double a = avgByLayer[l];
      double b = avgByLayer[layerCount - 1 - l];
      double pairMax = Math.max(a, b);
      if (pairMax > 1e-9) {
        imbalance = Math.max(imbalance, Math.abs(a - b) / pairMax);
      }
    }
    return new CopperDensityField(
        layerCount, gridW, gridH, density, minLayerDensity, maxLayerDensity, imbalance);
  }

  private static ReturnPathRisk[] evaluateReturnPathRisks(StructuralContext context) {
    List<ReturnPathRisk> risks = new ArrayList<>();
    PlaneCandidate[] planes = context.planesByLayer();
    for (LayerTransitionEvent ev : context.layerTransitions()) {
      if (ev == null) {
        continue;
      }
      boolean missingStitch = !ev.hasNearbyStitchVia();
      boolean splitPlane =
          isSplitPlane(planes, ev.fromLayer()) || isSplitPlane(planes, ev.toLayer());
      double severity = (missingStitch ? 0.6 : 0.1) + (splitPlane ? 0.4 : 0.0);
      risks.add(
          new ReturnPathRisk(
              ev.viaId(),
              ev.fromLayer(),
              splitPlane,
              false,
              missingStitch,
              Math.min(1.0, severity),
              DataFidelity.RELATIVE_FALLBACK));
    }
    for (AntipadWall wall : context.antipadWalls()) {
      if (wall == null) {
        continue;
      }
      double severity = Math.min(1.0, 0.25 + 0.1 * Math.max(0, wall.drillCount() - 1));
      risks.add(
          new ReturnPathRisk(
              wall.clusterId(),
              wall.layer(),
              false,
              true,
              false,
              severity,
              DataFidelity.RELATIVE_FALLBACK));
    }
    risks.sort(
        Comparator.comparingInt(ReturnPathRisk::layer).thenComparingInt(ReturnPathRisk::itemId));
    return risks.toArray(new ReturnPathRisk[0]);
  }

  private static ViaParasiticModel[] evaluateViaModels(
      StructuralContext context, LayerStackup stackup) {
    ViaClassification[] vias = context.vias();
    Map<Integer, Integer> sharedCount = new HashMap<>();
    for (ForeignViaPair pair : context.sharedSpanViaPairs()) {
      if (pair == null) {
        continue;
      }
      sharedCount.merge(pair.firstViaId(), 1, Integer::sum);
      sharedCount.merge(pair.secondViaId(), 1, Integer::sum);
    }

    ViaParasiticModel[] result = new ViaParasiticModel[vias.length];
    int out = 0;
    for (ViaClassification via : vias) {
      if (via == null) {
        continue;
      }
      int activeSpan = Math.max(1, via.maxActiveLayer() - via.minActiveLayer());
      int stubLayers = Math.max(0, via.upperStubLayers()) + Math.max(0, via.lowerStubLayers());
      double relativeL = activeSpan + 0.5 * stubLayers;

      Double activeLenMm =
          stackup != null
              ? stackup.verticalDistanceMm(via.minActiveLayer(), via.maxActiveLayer())
              : null;
      Double estNh =
          (activeLenMm != null && Double.isFinite(activeLenMm) && activeLenMm > 0.0)
              ? activeLenMm * NOMINAL_VIA_NH_PER_MM
              : null;

      Double er = resolveErForLayer(stackup, via.minActiveLayer());
      Double stubGhz =
          (via.stubLengthMm() != null && er != null)
              ? QuasiStaticRlgcCache.stubResonanceGhz(via.stubLengthMm(), er)
              : null;
      DataFidelity fidelity =
          (estNh != null || stubGhz != null)
              ? DataFidelity.CALIBRATED
              : DataFidelity.RELATIVE_FALLBACK;

      result[out++] =
          new ViaParasiticModel(
              via.itemId(),
              via.kind(),
              relativeL,
              estNh,
              stubGhz,
              sharedCount.getOrDefault(via.itemId(), 0),
              fidelity);
    }
    return out == result.length ? result : Arrays.copyOf(result, out);
  }

  private static DiscontinuityReport[] evaluateDiscontinuities(TraceTopologySummary topo) {
    if (topo == null) {
      return new DiscontinuityReport[0];
    }
    TreeMap<Integer, Integer> acuteCounts = new TreeMap<>();
    if (topo.acuteCornerTraceIds() != null) {
      for (int id : topo.acuteCornerTraceIds()) {
        acuteCounts.merge(id, 1, Integer::sum);
      }
    }
    Set<Integer> neckDowns = new HashSet<>();
    if (topo.neckDownTraceIds() != null) {
      for (int id : topo.neckDownTraceIds()) {
        neckDowns.add(id);
      }
    }
    Set<Integer> stubs = new HashSet<>();
    if (topo.danglingStubTraceIds() != null) {
      for (int id : topo.danglingStubTraceIds()) {
        stubs.add(id);
      }
    }

    TreeMap<Integer, Boolean> allIds = new TreeMap<>();
    acuteCounts.keySet().forEach(id -> allIds.put(id, Boolean.TRUE));
    neckDowns.forEach(id -> allIds.put(id, Boolean.TRUE));
    stubs.forEach(id -> allIds.put(id, Boolean.TRUE));

    DiscontinuityReport[] reports = new DiscontinuityReport[allIds.size()];
    int idx = 0;
    for (int traceId : allIds.keySet()) {
      int acutes = acuteCounts.getOrDefault(traceId, 0);
      boolean neck = neckDowns.contains(traceId);
      boolean stub = stubs.contains(traceId);
      double severity = Math.min(1.0, (acutes * 0.25) + (neck ? 0.35 : 0.0) + (stub ? 0.5 : 0.0));
      reports[idx++] = new DiscontinuityReport(traceId, acutes, neck, stub, severity);
    }
    return reports;
  }

  private static CouplingScore[] evaluateCouplings(
      BasicBoard board,
      StructuralContext context,
      LayerStackup stackup,
      double unitsPerMm,
      Stoppable stoppable) {
    record SegEntry(
        int layer,
        int netNo,
        int hw,
        double x1,
        double y1,
        double x2,
        double y2,
        double minX,
        double maxX) {}
    List<SegEntry> segs = new ArrayList<>();
    for (Trace t : board.getTraces()) {
      if (!(t instanceof PolylineTrace pt) || pt.netCount() == 0) {
        continue;
      }
      int netNo = pt.getNetNumber(0);
      Polyline poly = pt.polyline();
      for (int c = 0, cn = poly.cornerCount() - 1; c < cn; c++) {
        FloatPoint p1 = poly.corner(c).toFloat();
        FloatPoint p2 = poly.corner(c + 1).toFloat();
        if (Math.hypot(p2.x - p1.x, p2.y - p1.y) < 1.0) {
          continue;
        }
        segs.add(
            new SegEntry(
                pt.getLayer(),
                netNo,
                pt.getHalfWidth(),
                p1.x,
                p1.y,
                p2.x,
                p2.y,
                Math.min(p1.x, p2.x),
                Math.max(p1.x, p2.x)));
      }
    }
    segs.sort(
        Comparator.comparingDouble(SegEntry::minX)
            .thenComparingInt(SegEntry::layer)
            .thenComparingInt(SegEntry::netNo));

    List<CouplingScore> scores = new ArrayList<>();
    double maxWindowUnits = Math.max(1.0, 2.0 * unitsPerMm);
    QuasiStaticRlgcCache cache = new QuasiStaticRlgcCache();

    for (int i = 0, n = segs.size(); i < n && scores.size() < MAX_COUPLING_RECORDS; i++) {
      if ((i & 255) == 0) {
        checkCancelled(stoppable);
      }
      SegEntry a = segs.get(i);
      double aLen = Math.hypot(a.x2 - a.x1, a.y2 - a.y1);
      double ux = (a.x2 - a.x1) / aLen;
      double uy = (a.y2 - a.y1) / aLen;

      for (int j = i + 1; j < n && scores.size() < MAX_COUPLING_RECORDS; j++) {
        SegEntry b = segs.get(j);
        if (b.minX > a.maxX + maxWindowUnits) {
          break;
        }
        if (b.netNo == a.netNo) {
          continue;
        }
        int layerDiff = Math.abs(a.layer - b.layer);
        if (layerDiff > 1) {
          continue;
        }
        // Broadside coupling blocked if either layer is a reference plane separating them
        boolean broadside = layerDiff == 1;
        if (broadside
            && (context.isReferencePlaneLayer(a.layer) || context.isReferencePlaneLayer(b.layer))) {
          continue;
        }

        double bLen = Math.hypot(b.x2 - b.x1, b.y2 - b.y1);
        double vx = (b.x2 - b.x1) / bLen;
        double vy = (b.y2 - b.y1) / bLen;
        double align = Math.abs(ux * vx + uy * vy);
        if (align < 0.85) {
          continue;
        }
        double p1 = (b.x1 - a.x1) * ux + (b.y1 - a.y1) * uy;
        double p2 = (b.x2 - a.x1) * ux + (b.y2 - a.y1) * uy;
        double overlap = Math.min(aLen, Math.max(p1, p2)) - Math.max(0.0, Math.min(p1, p2));
        if (overlap <= 0.0) {
          continue;
        }
        double perpDist = Math.abs((b.x1 - a.x1) * (-uy) + (b.y1 - a.y1) * ux);
        double edgeGap = Math.max(0.0, perpDist - a.hw - b.hw);
        if (edgeGap > maxWindowUnits) {
          continue;
        }

        Double hUm = resolveHeightBelowUm(stackup, a.layer);
        Double er = resolveErForLayer(stackup, a.layer);
        double k;
        DataFidelity fidelity;
        if (hUm != null && er != null) {
          double gapUm = (edgeGap / unitsPerMm) * 1000.0;
          double wUm = ((2.0 * a.hw) / unitsPerMm) * 1000.0;
          Boolean air = resolveOuterAir(stackup, a.layer);
          CrossSectionResult xsec = cache.evaluate(Boolean.FALSE.equals(air), hUm, wUm, gapUm, er);
          k = xsec.couplingCoeff();
          fidelity = xsec.fidelity();
        } else {
          double refScale = Math.max(1.0, 4.0 * a.hw);
          k = QuasiStaticRlgcCache.lorentzianDecay(edgeGap, refScale);
          fidelity = DataFidelity.RELATIVE_FALLBACK;
        }
        if (broadside) {
          k *= BROADSIDECROSS_DECAY;
        }
        int nLo = Math.min(a.netNo, b.netNo);
        int nHi = Math.max(a.netNo, b.netNo);
        scores.add(
            new CouplingScore(nLo, nHi, a.layer, b.layer, broadside, align * k, edgeGap, fidelity));
      }
    }

    scores.sort(
        Comparator.comparingInt(CouplingScore::layerA)
            .thenComparingInt(CouplingScore::layerB)
            .thenComparingInt(CouplingScore::netA)
            .thenComparingInt(CouplingScore::netB));
    return scores.toArray(new CouplingScore[0]);
  }

  private static boolean isSplitPlane(PlaneCandidate[] planes, int layer) {
    if (planes == null || layer < 0 || layer >= planes.length || planes[layer] == null) {
      return false;
    }
    return planes[layer].status() == PlaneStatus.SPLIT_CANDIDATE;
  }

  private static Double resolveHeightBelowUm(LayerStackup stackup, int layer) {
    if (stackup == null || layer < 0 || layer >= stackup.layerCount()) {
      return null;
    }
    LayerSpec spec = stackup.layers().get(layer);
    return (spec != null && spec.hasDielectricBelow()) ? spec.dielectricGapBelowUm() : null;
  }

  private static Double resolveErForLayer(LayerStackup stackup, int layer) {
    if (stackup == null || layer < 0 || layer >= stackup.layerCount()) {
      return null;
    }
    LayerSpec spec = stackup.layers().get(layer);
    if (spec != null && spec.hasDielectricBelow()) {
      return spec.relativePermittivityBelow();
    }
    if (layer > 0) {
      LayerSpec above = stackup.layers().get(layer - 1);
      if (above != null && above.hasDielectricBelow()) {
        return above.relativePermittivityBelow();
      }
    }
    return stackup.hasCompleteDielectric() ? DEFAULT_FALLBACK_ER : null;
  }

  private static Boolean resolveOuterAir(LayerStackup stackup, int layer) {
    if (stackup == null || layer < 0 || layer >= stackup.layerCount()) {
      return null;
    }
    LayerSpec spec = stackup.layers().get(layer);
    return spec != null ? spec.outerAirExposed() : null;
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

  private static int toCell(double coord, long origin, double cellSize, int dim) {
    int c = (int) Math.floor((coord - origin) / cellSize);
    return Math.max(0, Math.min(c, dim - 1));
  }

  private static int clampLayer(int layer, int layerCount) {
    return Math.max(0, Math.min(layer, layerCount - 1));
  }

  private static void checkCancelled(Stoppable stoppable) {
    if (Thread.currentThread().isInterrupted()
        || (stoppable != null && stoppable.isStopRequested())) {
      throw new IllegalStateException("Parasitic modeling cancelled");
    }
  }
}
