package app.freerouting.drc;

import app.freerouting.autoroute.plane.FastPlaneConnectivityGrid;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks whether trace segments on a signal layer are continuously backed by conductive copper on
 * an adjacent reference plane (#1249).
 */
public final class ReferencePlaneChecker {

  private static final double EPS = 1e-9;

  private ReferencePlaneChecker() {}

  /** A trace segment that lacks continuous reference-plane copper beneath it. */
  public record Gap(String netName, int signalLayer, int referenceLayer, double coverageFraction) {}

  /** Summary report of reference-plane continuity verification. */
  public record Report(List<Gap> gaps, double overallCoverageFraction) {

    /** Formats a deterministic, locale-independent summary line for logs. */
    public String formatSummary() {
      return String.format(
          Locale.ROOT,
          "Reference-plane check: %.1f%% coverage, %d gap(s)",
          overallCoverageFraction * 100.0,
          gaps.size());
    }
  }

  /**
   * Checks all {@link PolylineTrace} segments on {@code signalLayer} belonging to nets in {@code
   * targetNetClasses} (all nets when null/empty) against {@code referenceGrid}.
   *
   * @param board routing board containing traces and net metadata
   * @param signalLayer copper layer index of the signal traces
   * @param referenceLayer copper layer index of the reference plane
   * @param referenceGrid rasterized conductivity grid of the reference plane
   * @param targetNetClasses optional net class names to inspect; checks all nets if null/empty
   * @param lateralMarginWidthMultiplier lateral margin as a multiple of trace width (e.g. 3.0)
   */
  public static Report check(
      RoutingBoard board,
      int signalLayer,
      int referenceLayer,
      FastPlaneConnectivityGrid referenceGrid,
      Set<String> targetNetClasses,
      double lateralMarginWidthMultiplier) {
    if (board == null || referenceGrid == null) {
      return new Report(List.of(), 0.0);
    }
    List<Trace> traces = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      if (trace.getLayer() == signalLayer) {
        traces.add(trace);
      }
    }
    traces.sort(Comparator.comparingInt(Item::getId));

    List<Gap> gaps = new ArrayList<>();
    double weightedCoverage = 0.0;
    double totalLength = 0.0;
    double marginFactor = Math.max(0.0, lateralMarginWidthMultiplier);
    for (Trace trace : traces) {
      if (!(trace instanceof PolylineTrace polylineTrace) || trace.netCount() == 0) {
        continue;
      }
      List<String> matchingNetNames = new ArrayList<>();
      for (int n = 0; n < trace.netCount(); n++) {
        int netNo = trace.getNetNumber(n);
        Net net = board.rules.nets.get(netNo);
        String netName = net != null ? net.name : "net_" + netNo;
        String netClass =
            net != null && net.getNetClass() != null ? net.getNetClass().getName() : "";
        if (targetNetClasses == null
            || targetNetClasses.isEmpty()
            || targetNetClasses.contains(netClass)) {
          matchingNetNames.add(netName);
        }
      }
      if (matchingNetNames.isEmpty()) {
        continue;
      }
      double lateralMargin = 2.0 * trace.getHalfWidth() * marginFactor;
      FloatPoint[] corners = polylineTrace.polyline().cornerApproxArr();
      for (int i = 0; i + 1 < corners.length; i++) {
        FloatPoint a = corners[i];
        FloatPoint b = corners[i + 1];
        double segLen = Math.hypot(b.x - a.x, b.y - a.y);
        if (segLen <= EPS) {
          continue;
        }
        double cov = referenceGrid.segmentCoverageFraction(a.x, a.y, b.x, b.y, lateralMargin);
        weightedCoverage += cov * segLen;
        totalLength += segLen;
        if (cov < 1.0 - 1e-6) {
          for (String netName : matchingNetNames) {
            gaps.add(new Gap(netName, signalLayer, referenceLayer, cov));
          }
        }
      }
    }
    double overall = totalLength <= EPS ? 1.0 : weightedCoverage / totalLength;
    return new Report(List.copyOf(gaps), overall);
  }
}
