package app.freerouting.board.trace;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntDirection;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Scans routed traces of a net to identify candidate straight corridors suitable for inserting
 * trace length tuning meander patterns.
 */
public final class TraceCorridorScanner {

  private static final int MAX_PROBES_PER_CORRIDOR = 256;
  private static final int MAX_SUB_CORRIDOR_CANDIDATES = 8;

  private TraceCorridorScanner() {
    // Utility class
  }

  /**
   * Represents an evaluated straight corridor segment along a routed trace.
   *
   * @param trace the trace containing this corridor
   * @param segmentIndex the 0-based corner index where this segment begins
   * @param startPoint starting corner of the segment
   * @param endPoint ending corner of the segment
   * @param length length of the segment in board units
   * @param leftClearDepth maximum unobstructed perpendicular depth on the left side (+90°)
   * @param rightClearDepth maximum unobstructed perpendicular depth on the right side (-90°)
   */
  public record CandidateCorridor(
      PolylineTrace trace,
      int segmentIndex,
      Point startPoint,
      Point endPoint,
      double length,
      double leftClearDepth,
      double rightClearDepth) {

    /** Returns the maximum clear depth across both left and right sides. */
    public double maxClearDepth() {
      return Math.max(leftClearDepth, rightClearDepth);
    }

    /** Returns the usable area capacity score (length * maxClearDepth). */
    public double capacity() {
      return length * maxClearDepth();
    }

    /** Returns true if at least one side has clear depth >= minAmplitude. */
    public boolean hasMinimumClearance(double minAmplitude) {
      return maxClearDepth() >= minAmplitude;
    }

    /** Returns the preferred normal direction with the greatest clear depth. */
    public Direction preferredNormal() {
      Direction baseDir = Direction.getInstance(startPoint, endPoint);
      if (baseDir == null) {
        return null;
      }
      return (leftClearDepth >= rightClearDepth)
          ? baseDir.turn45Degree(2)
          : baseDir.turn45Degree(-2);
    }

    /**
     * Calculates the minimum Euclidean distance from this corridor segment to a target point.
     * Useful for prioritizing corridors closest to uncoupled differential pair bends.
     */
    public double distanceTo(Point point) {
      if (point == null) {
        return Double.MAX_VALUE;
      }
      FloatPoint fp = point.toFloat();
      FloatPoint s = startPoint.toFloat();
      FloatPoint e = endPoint.toFloat();
      double segLenSq = (e.x - s.x) * (e.x - s.x) + (e.y - s.y) * (e.y - s.y);
      if (segLenSq <= 0.0) {
        return fp.distance(s);
      }
      double t =
          Math.max(
              0.0,
              Math.min(1.0, ((fp.x - s.x) * (e.x - s.x) + (fp.y - s.y) * (e.y - s.y)) / segLenSq));
      double projX = s.x + t * (e.x - s.x);
      double projY = s.y + t * (e.y - s.y);
      return Math.hypot(fp.x - projX, fp.y - projY);
    }

    /**
     * Computes an EDA quality-weighted score balancing corridor usable capacity with proximity to a
     * target point. Spacious, high-clearance corridors near the target score highest, while cramped
     * stubs are heavily penalized.
     *
     * @param targetPoint the reference point (e.g. uncoupled bend or pin)
     * @param characteristicDistance distance normalization constant in board units
     * @return quality score for sorting candidate corridors
     */
    public double qualityScore(Point targetPoint, double characteristicDistance) {
      if (targetPoint == null) {
        return capacity();
      }
      double dist = distanceTo(targetPoint);
      double normDist = dist / Math.max(1.0, characteristicDistance);
      return capacity() / (1.0 + normDist);
    }
  }

  /**
   * Scans all non-user-fixed traces of the specified net and extracts candidate straight corridors.
   *
   * @param board the routing board
   * @param net the net whose traces should be scanned
   * @param minLength minimum straight segment length required
   * @param minAmplitude minimum required amplitude
   * @param maxTestAmplitude maximum amplitude depth to probe
   * @return deterministically ordered list of candidate corridors
   */
  public static List<CandidateCorridor> scanCorridors(
      RoutingBoard board, Net net, double minLength, double minAmplitude, double maxTestAmplitude) {
    if (board == null || net == null || minLength <= 0.0) {
      return Collections.emptyList();
    }

    Collection<Item> connectables = board.getConnectableItems(net.netNumber);
    List<CandidateCorridor> candidates = new ArrayList<>();
    int[] netNoArr = new int[] {net.netNumber};

    Set<Point> terminalCenters = new HashSet<>();
    for (Item item : connectables) {
      if (item instanceof DrillItem drillItem) {
        terminalCenters.add(drillItem.getCenter());
      }
    }

    double oneMm = getOneMm(board);
    ShapeSearchTree searchTree =
        board.searchTreeManager != null ? board.searchTreeManager.getDefaultTree() : null;
    List<TreeEntry> reusableEntries = new ArrayList<>();
    List<double[]> obstacleIntervals = new ArrayList<>();
    List<double[]> leftObstacleIntervals = new ArrayList<>();
    List<double[]> rightObstacleIntervals = new ArrayList<>();

    for (Item item : connectables) {
      if (!(item instanceof PolylineTrace trace)) {
        continue;
      }
      if (trace.isUserFixed() || trace.netCount() != 1 || !trace.containsNet(net.netNumber)) {
        continue;
      }

      int cornerCount = trace.cornerCount();
      if (cornerCount < 2) {
        continue;
      }

      int layer = trace.getLayer();
      int halfWidth = trace.getHalfWidth();
      int clearanceClass = trace.clearanceClassIndex();
      int selfClearance = board.clearanceValue(clearanceClass, clearanceClass, layer);

      double terminalTolerance = Math.max(0.05 * oneMm, 3.0 * halfWidth);
      double leadInDistance = Math.max(oneMm, 6.0 * halfWidth);
      double probeDist = (maxTestAmplitude > 0.0) ? maxTestAmplitude : 0.2 * oneMm;

      boolean startsAtTerminal =
          isNearTerminal(trace.firstCorner(), terminalCenters, terminalTolerance);
      boolean endsAtTerminal =
          isNearTerminal(trace.lastCorner(), terminalCenters, terminalTolerance);

      for (int i = 0; i < cornerCount - 1; i++) {
        Point p0 = trace.polyline().corner(i);
        Point p1 = trace.polyline().corner(i + 1);

        FloatPoint fp0 = p0.toFloat();
        FloatPoint fp1 = p1.toFloat();
        double segLength = fp0.distance(fp1);

        boolean segStartsAtTerminal =
            (i == 0 && startsAtTerminal) || isNearTerminal(p0, terminalCenters, terminalTolerance);
        boolean segEndsAtTerminal =
            (i == cornerCount - 2 && endsAtTerminal)
                || isNearTerminal(p1, terminalCenters, terminalTolerance);

        double leadInStart = segStartsAtTerminal ? leadInDistance : 0.0;
        double leadInEnd = segEndsAtTerminal ? leadInDistance : 0.0;
        double totalLeadIn = leadInStart + leadInEnd;

        if (segLength < minLength + totalLeadIn) {
          continue;
        }

        Direction baseDir = Direction.getInstance(p0, p1);
        if (baseDir == null || !baseDir.isMultipleOf45Degree()) {
          continue;
        }

        Point effStart = p0;
        Point effEnd = p1;
        double effLength = segLength;

        if (totalLeadIn > 0.0) {
          double ux = (fp1.x - fp0.x) / segLength;
          double uy = (fp1.y - fp0.y) / segLength;

          if (segStartsAtTerminal) {
            effStart =
                new IntPoint(
                    (int) Math.round(fp0.x + ux * leadInStart),
                    (int) Math.round(fp0.y + uy * leadInStart));
          }
          if (segEndsAtTerminal) {
            effEnd =
                new IntPoint(
                    (int) Math.round(fp1.x - ux * leadInEnd),
                    (int) Math.round(fp1.y - uy * leadInEnd));
          }
          effLength = effStart.toFloat().distance(effEnd.toFloat());
          if (effLength < minLength) {
            continue;
          }
        }

        double[] clearDepths =
            evaluateCorridorClearance(
                board,
                searchTree,
                trace,
                effStart,
                effEnd,
                effLength,
                baseDir,
                layer,
                netNoArr,
                halfWidth,
                clearanceClass,
                selfClearance,
                probeDist,
                oneMm,
                reusableEntries,
                obstacleIntervals,
                leftObstacleIntervals,
                rightObstacleIntervals);

        double leftClear = clearDepths[0];
        double rightClear = clearDepths[1];

        if (Math.max(leftClear, rightClear) >= minAmplitude) {
          candidates.add(
              new CandidateCorridor(trace, i, effStart, effEnd, effLength, leftClear, rightClear));
        } else {
          // A localized obstacle (e.g. a nearby via or crossing trace) can block one end of an
          // otherwise open straight segment; recover the longest unobstructed sub-corridor using
          // the exact projected obstacle intervals from the search tree.
          CandidateCorridor sub =
              findLongestClearSubCorridor(
                  board,
                  searchTree,
                  trace,
                  i,
                  effStart,
                  effEnd,
                  effLength,
                  baseDir,
                  layer,
                  netNoArr,
                  halfWidth,
                  clearanceClass,
                  selfClearance,
                  minLength,
                  minAmplitude,
                  probeDist,
                  oneMm,
                  reusableEntries,
                  leftObstacleIntervals,
                  rightObstacleIntervals);
          if (sub != null) {
            candidates.add(sub);
          }
        }
      }
    }

    candidates.sort(
        Comparator.comparingDouble(CandidateCorridor::capacity)
            .thenComparingDouble(CandidateCorridor::length)
            .reversed()
            .thenComparingInt(c -> c.trace().getId())
            .thenComparingInt(CandidateCorridor::segmentIndex));
    return candidates;
  }

  /**
   * Scans candidate straight corridors for the specified net and sorts them using an EDA quality
   * metric that balances usable capacity with proximity to a target point.
   *
   * @param board the routing board
   * @param net the net whose traces should be scanned
   * @param minLength minimum straight segment length required
   * @param minAmplitude minimum required amplitude
   * @param maxTestAmplitude maximum amplitude depth to probe
   * @param targetPoint the reference point to measure proximity against
   * @return deterministically ordered list of candidate corridors
   */
  public static List<CandidateCorridor> scanCorridorsNearPoint(
      RoutingBoard board,
      Net net,
      double minLength,
      double minAmplitude,
      double maxTestAmplitude,
      Point targetPoint) {
    List<CandidateCorridor> corridors =
        scanCorridors(board, net, minLength, minAmplitude, maxTestAmplitude);
    if (corridors.isEmpty() || targetPoint == null) {
      return corridors;
    }
    double charDist = 2.5 * getOneMm(board);

    List<CandidateCorridor> sorted = new ArrayList<>(corridors);
    sorted.sort(
        Comparator.comparingDouble((CandidateCorridor c) -> c.qualityScore(targetPoint, charDist))
            .reversed()
            .thenComparing(Comparator.comparingDouble(CandidateCorridor::capacity).reversed())
            .thenComparingInt(c -> c.trace().getId())
            .thenComparingInt(CandidateCorridor::segmentIndex));
    return sorted;
  }

  private static double[] evaluateCorridorClearance(
      RoutingBoard board,
      ShapeSearchTree searchTree,
      PolylineTrace trace,
      Point effStart,
      Point effEnd,
      double effLength,
      Direction baseDir,
      int layer,
      int[] netNoArr,
      int halfWidth,
      int clearanceClass,
      int selfClearance,
      double probeDist,
      double oneMm,
      List<TreeEntry> reusableEntries,
      List<double[]> obstacleIntervals,
      List<double[]> leftObstacleIntervals,
      List<double[]> rightObstacleIntervals) {
    FloatPoint s = effStart.toFloat();
    FloatPoint e = effEnd.toFloat();
    double dx = e.x - s.x;
    double dy = e.y - s.y;
    double lenSq = dx * dx + dy * dy;

    obstacleIntervals.clear();
    if (leftObstacleIntervals != null) {
      leftObstacleIntervals.clear();
    }
    if (rightObstacleIntervals != null) {
      rightObstacleIntervals.clear();
    }
    if (searchTree != null && lenSq > 0.0) {
      int pad = (int) Math.ceil(probeDist + halfWidth + Math.max(0, selfClearance));
      int minX = (int) Math.floor(Math.min(s.x, e.x)) - pad;
      int minY = (int) Math.floor(Math.min(s.y, e.y)) - pad;
      int maxX = (int) Math.ceil(Math.max(s.x, e.x)) + pad;
      int maxY = (int) Math.ceil(Math.max(s.y, e.y)) + pad;
      IntBox corridorBox = new IntBox(minX, minY, maxX, maxY);

      reusableEntries.clear();
      searchTree.overlappingTreeEntriesWithClearance(
          corridorBox, layer, netNoArr, clearanceClass, reusableEntries);

      int netNo = netNoArr[0];
      double segLen = Math.sqrt(lenSq);
      double marginT = (halfWidth + Math.max(0, selfClearance)) / segLen;
      double sideMargin = halfWidth + Math.max(0, selfClearance);
      // Unit left normal (+90° from segment direction)
      double lnx = -dy / segLen;
      double lny = dx / segLen;

      for (TreeEntry entry : reusableEntries) {
        if (!(entry.object instanceof Item obstacle) || obstacle == trace) {
          continue;
        }
        boolean isObstacle;
        if (obstacle instanceof BoardOutline outline) {
          isObstacle = !outline.exemptsTrace(entry.shapeIndexInObject, netNoArr);
        } else {
          isObstacle = obstacle.isTraceObstacle(netNo, entry.shapeIndexInObject);
        }
        if (!isObstacle) {
          continue;
        }
        TileShape obsShape = obstacle.getTreeShape(searchTree, entry.shapeIndexInObject);
        if (obsShape == null) {
          continue;
        }
        IntBox obsBox = obsShape.boundingBox();
        double minProjT = 1.0;
        double maxProjT = 0.0;
        double minSide = Double.POSITIVE_INFINITY;
        double maxSide = Double.NEGATIVE_INFINITY;
        double[] cornerX = {obsBox.ll.x, obsBox.ur.x};
        double[] cornerY = {obsBox.ll.y, obsBox.ur.y};
        for (double cx : cornerX) {
          for (double cy : cornerY) {
            double rx = cx - s.x;
            double ry = cy - s.y;
            double t = (rx * dx + ry * dy) / lenSq;
            if (t < minProjT) {
              minProjT = t;
            }
            if (t > maxProjT) {
              maxProjT = t;
            }
            double side = rx * lnx + ry * lny;
            if (side < minSide) {
              minSide = side;
            }
            if (side > maxSide) {
              maxSide = side;
            }
          }
        }
        double clampedMin = Math.max(0.02, minProjT - marginT);
        double clampedMax = Math.min(0.98, maxProjT + marginT);
        if (clampedMax >= clampedMin) {
          double[] iv = new double[] {clampedMin, clampedMax};
          obstacleIntervals.add(iv);
          if (leftObstacleIntervals != null && maxSide >= -sideMargin) {
            leftObstacleIntervals.add(iv);
          }
          if (rightObstacleIntervals != null && minSide <= sideMargin) {
            rightObstacleIntervals.add(iv);
          }
        }
      }

      boolean outOfBounds =
          board.boundingBox != null
              && (corridorBox.ll.x < board.boundingBox.ll.x
                  || corridorBox.ll.y < board.boundingBox.ll.y
                  || corridorBox.ur.x > board.boundingBox.ur.x
                  || corridorBox.ur.y > board.boundingBox.ur.y);
      if (obstacleIntervals.isEmpty() && !outOfBounds) {
        return new double[] {probeDist, probeDist};
      }
      if (outOfBounds) {
        double[] oob = new double[] {0.05, 0.95};
        obstacleIntervals.add(oob);
        if (leftObstacleIntervals != null) {
          leftObstacleIntervals.add(oob);
        }
        if (rightObstacleIntervals != null) {
          rightObstacleIntervals.add(oob);
        }
      }
    } else {
      double[] fallback = new double[] {0.05, 0.95};
      obstacleIntervals.add(fallback);
      if (leftObstacleIntervals != null) {
        leftObstacleIntervals.add(fallback);
      }
      if (rightObstacleIntervals != null) {
        rightObstacleIntervals.add(fallback);
      }
    }

    // Merge overlapping intervals and sample at pitch <= halfWidth + clearance so thin vias/pads
    // between deciles are never skipped.
    obstacleIntervals.sort(Comparator.comparingDouble(iv -> iv[0]));
    List<double[]> mergedIntervals = new ArrayList<>(obstacleIntervals.size());
    for (double[] iv : obstacleIntervals) {
      if (mergedIntervals.isEmpty() || iv[0] > mergedIntervals.getLast()[1]) {
        mergedIntervals.add(new double[] {iv[0], iv[1]});
      } else {
        mergedIntervals.getLast()[1] = Math.max(mergedIntervals.getLast()[1], iv[1]);
      }
    }
    double pitchStep =
        Math.max(Math.max(1.0, 0.02 * oneMm), halfWidth + Math.max(0, selfClearance));
    double dt = Math.min(0.10, pitchStep / Math.max(1.0, effLength));
    dt = Math.max(dt, 1.0 / MAX_PROBES_PER_CORRIDOR);

    Direction leftDir = baseDir.turn45Degree(2);
    Direction rightDir = baseDir.turn45Degree(-2);
    double[] leftOffset = getNormalOffset(leftDir, probeDist);
    double[] rightOffset = getNormalOffset(rightDir, probeDist);

    double leftClear = probeDist;
    double rightClear = probeDist;
    double lastSampleT = -1.0;
    int probeCount = 0;

    for (double[] interval : mergedIntervals) {
      double startT = interval[0];
      double endT = interval[1];
      for (double t = startT; t <= endT + 1e-9 && probeCount < MAX_PROBES_PER_CORRIDOR; t += dt) {
        double clampedT = Math.min(t, endT);
        if (clampedT - lastSampleT < 1e-6) {
          continue;
        }
        lastSampleT = clampedT;
        probeCount++;

        IntPoint samplePoint =
            new IntPoint(
                (int) Math.round(s.x + clampedT * dx), (int) Math.round(s.y + clampedT * dy));
        double curLeft =
            probeClearance(
                board,
                samplePoint,
                leftOffset,
                probeDist,
                layer,
                netNoArr,
                halfWidth,
                clearanceClass);
        double curRight =
            probeClearance(
                board,
                samplePoint,
                rightOffset,
                probeDist,
                layer,
                netNoArr,
                halfWidth,
                clearanceClass);
        leftClear = Math.min(leftClear, curLeft);
        rightClear = Math.min(rightClear, curRight);
        if (leftClear <= 0.0 && rightClear <= 0.0) {
          return new double[] {0.0, 0.0};
        }
      }
      if (endT - lastSampleT >= 1e-6 && probeCount < MAX_PROBES_PER_CORRIDOR) {
        lastSampleT = endT;
        probeCount++;
        IntPoint samplePoint =
            new IntPoint((int) Math.round(s.x + endT * dx), (int) Math.round(s.y + endT * dy));
        double curLeft =
            probeClearance(
                board,
                samplePoint,
                leftOffset,
                probeDist,
                layer,
                netNoArr,
                halfWidth,
                clearanceClass);
        double curRight =
            probeClearance(
                board,
                samplePoint,
                rightOffset,
                probeDist,
                layer,
                netNoArr,
                halfWidth,
                clearanceClass);
        leftClear = Math.min(leftClear, curLeft);
        rightClear = Math.min(rightClear, curRight);
        if (leftClear <= 0.0 && rightClear <= 0.0) {
          return new double[] {0.0, 0.0};
        }
      }
    }

    return new double[] {leftClear, rightClear};
  }

  /**
   * Recovers the longest contiguous obstacle-free sub-corridor along a segment whose full span fell
   * below {@code minAmplitude}, using the exact {@code obstacleIntervals} projected from the {@link
   * ShapeSearchTree} so narrow obstacles on long segments are never skipped by sampling.
   */
  private static CandidateCorridor findLongestClearSubCorridor(
      RoutingBoard board,
      ShapeSearchTree searchTree,
      PolylineTrace trace,
      int segmentIndex,
      Point effStart,
      Point effEnd,
      double effLength,
      Direction baseDir,
      int layer,
      int[] netNoArr,
      int halfWidth,
      int clearanceClass,
      int selfClearance,
      double minLength,
      double minAmplitude,
      double probeDist,
      double oneMm,
      List<TreeEntry> reusableEntries,
      List<double[]> leftObstacleIntervals,
      List<double[]> rightObstacleIntervals) {
    if (effLength < minLength
        || (leftObstacleIntervals.isEmpty() && rightObstacleIntervals.isEmpty())
        || !(effStart instanceof IntPoint intStart)
        || !(effEnd instanceof IntPoint intEnd)) {
      return null;
    }
    int dxInt = intEnd.x - intStart.x;
    int dyInt = intEnd.y - intStart.y;
    int totalSteps = Math.max(Math.abs(dxInt), Math.abs(dyInt));
    if (totalSteps <= 0) {
      return null;
    }
    int stepX = Integer.signum(dxInt);
    int stepY = Integer.signum(dyInt);

    // Build side-specific open gaps so a left-only obstacle does not split a clear right-side
    // corridor (and vice versa).
    List<double[]> openGaps = new ArrayList<>();
    appendOpenGaps(leftObstacleIntervals, openGaps);
    appendOpenGaps(rightObstacleIntervals, openGaps);

    // Prefer longest gaps first and verify exact clearance via evaluateCorridorClearance.
    openGaps.sort(
        Comparator.comparingDouble((double[] g) -> g[1] - g[0])
            .reversed()
            .thenComparingDouble(g -> g[0]));

    List<double[]> subIntervals = new ArrayList<>();
    int checked = 0;
    for (double[] gap : openGaps) {
      if (checked >= MAX_SUB_CORRIDOR_CANDIDATES || (gap[1] - gap[0]) * effLength < minLength) {
        break;
      }
      checked++;
      int k0 = (int) Math.ceil(gap[0] * totalSteps);
      int k1 = (int) Math.floor(gap[1] * totalSteps);
      if (k1 <= k0) {
        continue;
      }
      IntPoint subStart = new IntPoint(intStart.x + k0 * stepX, intStart.y + k0 * stepY);
      IntPoint subEnd = new IntPoint(intStart.x + k1 * stepX, intStart.y + k1 * stepY);
      double subLen = subStart.toFloat().distance(subEnd.toFloat());
      if (subLen < minLength) {
        continue;
      }
      double[] clear =
          evaluateCorridorClearance(
              board,
              searchTree,
              trace,
              subStart,
              subEnd,
              subLen,
              baseDir,
              layer,
              netNoArr,
              halfWidth,
              clearanceClass,
              selfClearance,
              probeDist,
              oneMm,
              reusableEntries,
              subIntervals,
              null,
              null);
      if (Math.max(clear[0], clear[1]) >= minAmplitude) {
        return new CandidateCorridor(
            trace, segmentIndex, subStart, subEnd, subLen, clear[0], clear[1]);
      }
    }
    return null;
  }

  private static void appendOpenGaps(List<double[]> intervals, List<double[]> outGaps) {
    // Stay strictly inside the [0.02, 0.98] range where projected obstacle intervals are clamped
    // by evaluateCorridorClearance so endpoint obstacles omitted by clamping cannot produce a gap.
    final double gapMin = 0.02;
    final double gapMax = 0.98;
    if (intervals == null || intervals.isEmpty()) {
      outGaps.add(new double[] {gapMin, gapMax});
      return;
    }
    intervals.sort(Comparator.comparingDouble(iv -> iv[0]));
    List<double[]> merged = new ArrayList<>(intervals.size());
    for (double[] iv : intervals) {
      if (merged.isEmpty() || iv[0] > merged.getLast()[1]) {
        merged.add(new double[] {iv[0], iv[1]});
      } else {
        merged.getLast()[1] = Math.max(merged.getLast()[1], iv[1]);
      }
    }
    double cursor = gapMin;
    for (double[] iv : merged) {
      if (iv[0] > cursor) {
        outGaps.add(new double[] {cursor, Math.min(iv[0], gapMax)});
      }
      cursor = Math.max(cursor, iv[1]);
      if (cursor >= gapMax) {
        return;
      }
    }
    if (cursor < gapMax) {
      outGaps.add(new double[] {cursor, gapMax});
    }
  }

  private static double getOneMm(RoutingBoard board) {
    if (board != null && board.communication != null) {
      double res = board.communication.getResolution(Unit.MM);
      if (res > 0.0) {
        return res;
      }
    }
    return 10000.0;
  }

  private static boolean isNearTerminal(Point point, Set<Point> terminalCenters, double tolerance) {
    if (point == null || terminalCenters.isEmpty()) {
      return false;
    }
    if (terminalCenters.contains(point)) {
      return true;
    }
    FloatPoint fp = point.toFloat();
    for (Point tc : terminalCenters) {
      if (fp.distance(tc.toFloat()) <= tolerance) {
        return true;
      }
    }
    return false;
  }

  private static double[] getNormalOffset(Direction normalDir, double distance) {
    if (normalDir == null || distance <= 0.0) {
      return new double[] {0.0, 0.0};
    }
    double vx;
    double vy;
    if (normalDir instanceof IntDirection intDir) {
      vx = intDir.x;
      vy = intDir.y;
    } else {
      FloatPoint normVec = normalDir.getVector().toFloat();
      vx = normVec.x;
      vy = normVec.y;
    }
    double normLen = Math.hypot(vx, vy);
    if (normLen <= 0.0) {
      return new double[] {0.0, 0.0};
    }
    return new double[] {(vx / normLen) * distance, (vy / normLen) * distance};
  }

  private static double probeClearance(
      RoutingBoard board,
      IntPoint fromPoint,
      double[] normalOffset,
      double probeDistance,
      int layer,
      int[] netNumbers,
      int halfWidth,
      int clearanceClass) {
    if (normalOffset == null || (normalOffset[0] == 0.0 && normalOffset[1] == 0.0)) {
      return 0.0;
    }

    IntPoint targetPoint =
        new IntPoint(
            (int) Math.round(fromPoint.x + normalOffset[0]),
            (int) Math.round(fromPoint.y + normalOffset[1]));
    double allowed =
        board.checkTraceSegment(
            fromPoint, targetPoint, layer, netNumbers, halfWidth, clearanceClass, false);

    if (allowed == Integer.MAX_VALUE || allowed >= probeDistance) {
      return probeDistance;
    }
    return Math.max(0.0, allowed);
  }
}
