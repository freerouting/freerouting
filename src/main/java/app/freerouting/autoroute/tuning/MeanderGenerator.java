package app.freerouting.autoroute.tuning;

import app.freerouting.geometry.planar.*;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.NetMeanderConstraint;
import java.util.ArrayList;
import java.util.List;

/**
 * Generates 45-degree and orthogonal serpentine meander (accordion) patterns and differential pair
 * skew bumps along straight trace segments to achieve target trace lengths.
 */
public final class MeanderGenerator {

  private static final double SQRT2 = Math.sqrt(2.0);
  private static final int BINARY_SEARCH_STEPS = 6;

  private MeanderGenerator() {
    // Utility class
  }

  /**
   * Generates a meander polyline replacing a straight segment to add {@code targetExtraLength}.
   *
   * @param startPoint starting point of the straight baseline segment
   * @param endPoint ending point of the straight baseline segment
   * @param targetExtraLength extra length (in board units) to add
   * @param constraint meander pattern geometric constraints
   * @param preferredNormal preferred perpendicular normal direction, or null for default left
   *     (+90°)
   * @param maxClearAmplitude maximum clear amplitude available from obstacles, or <= 0 for
   *     unconstrained
   * @param fortyFiveDegreeOnly if true, restricts all meander legs to 45-degree increments
   * @return array of points representing the meandered path, or null if a meander cannot fit
   */
  public static Point[] generateMeander(
      Point startPoint,
      Point endPoint,
      double targetExtraLength,
      NetMeanderConstraint constraint,
      Direction preferredNormal,
      double maxClearAmplitude,
      boolean fortyFiveDegreeOnly) {
    return generateMeander(
        startPoint,
        endPoint,
        targetExtraLength,
        constraint,
        preferredNormal,
        maxClearAmplitude,
        fortyFiveDegreeOnly,
        0.0,
        0.0);
  }

  /**
   * Generates a meander polyline replacing a straight segment while enforcing explicit board-scale
   * leg-spacing and feature-size floors.
   *
   * @param startPoint starting point of the straight baseline segment
   * @param endPoint ending point of the straight baseline segment
   * @param targetExtraLength extra length (in board units) to add
   * @param constraint meander pattern geometric constraints
   * @param preferredNormal preferred perpendicular normal direction, or null for default left
   *     (+90°)
   * @param maxClearAmplitude maximum clear amplitude available from obstacles, or <= 0 for
   *     unconstrained
   * @param fortyFiveDegreeOnly if true, restricts all meander legs to 45-degree increments
   * @param minCenterSpacing minimum center-to-center leg spacing floor in board units (<= 0 to rely
   *     purely on {@code constraint.spacing()})
   * @param minFeatureFloor minimum manufacturing excursion floor in board units (<= 0 to derive
   *     proportionally from active scale)
   * @return array of points representing the meandered path, or null if a meander cannot fit
   */
  public static Point[] generateMeander(
      Point startPoint,
      Point endPoint,
      double targetExtraLength,
      NetMeanderConstraint constraint,
      Direction preferredNormal,
      double maxClearAmplitude,
      boolean fortyFiveDegreeOnly,
      double minCenterSpacing,
      double minFeatureFloor) {
    if (startPoint == null || endPoint == null || targetExtraLength <= 0.0 || constraint == null) {
      return null;
    }
    if (startPoint.equals(endPoint)) {
      return null;
    }

    FloatPoint p0 = startPoint.toFloat();
    FloatPoint p1 = endPoint.toFloat();

    double vx = p1.x - p0.x;
    double vy = p1.y - p0.y;
    double length = Math.hypot(vx, vy);

    if (length < 2.0) {
      return null;
    }

    Direction baseDir = Direction.getInstance(startPoint, endPoint);
    if (baseDir == null) {
      return null;
    }
    if (fortyFiveDegreeOnly && !baseDir.isMultipleOf45Degree()) {
      return null;
    }

    double effSpacing =
        constraint.spacing() > 0.0
            ? constraint.spacing()
            : ((maxClearAmplitude > 0.0)
                ? Math.max(6.0, maxClearAmplitude * 0.6)
                : Math.max(6.0, length * 0.06));
    if (minCenterSpacing > 0.0) {
      effSpacing = Math.max(effSpacing, minCenterSpacing);
    }

    // A single cycle spans effSpacing internally plus entry/exit margins totaling 3 * effSpacing.
    if (length < 3.0 * effSpacing) {
      return null;
    }

    double minAmp = constraint.minAmplitude() > 0.0 ? constraint.minAmplitude() : effSpacing * 0.35;
    double maxAmp =
        constraint.maxAmplitude() > 0.0
            ? constraint.maxAmplitude()
            : (maxClearAmplitude > 0.0
                ? maxClearAmplitude
                : Math.max(minAmp * 2.0, effSpacing * 2.0));

    if (maxClearAmplitude > 0.0) {
      maxAmp = Math.min(maxAmp, maxClearAmplitude);
    }

    double effFeatureFloor =
        minFeatureFloor > 0.0
            ? minFeatureFloor
            : Math.max(2.0, Math.min(effSpacing, maxAmp) / 30.0);

    // Allow smaller excursions for small deficits without violating minimum grid resolvability.
    double effMinAmp = Math.min(minAmp, Math.max(effFeatureFloor, targetExtraLength / 2.0));
    if (maxAmp < effMinAmp) {
      return null;
    }

    double usableLength = length - effSpacing;
    int maxCycles = (int) Math.floor(usableLength / (2.0 * effSpacing));
    if (maxCycles < 1) {
      return null;
    }

    CornerStyle cornerStyle = constraint.cornerStyle();
    double lossFactor =
        (cornerStyle == CornerStyle.CHAMFER || fortyFiveDegreeOnly)
            ? (2.0 - SQRT2)
            : (2.0 - (Math.PI / 2.0));
    double radiusFraction = 0.4 * (constraint.radiusPercentage() / 100.0);
    double cornerLossSlope = 4.0 * lossFactor * radiusFraction;

    double maxRadius = effSpacing * radiusFraction;
    double maxCornerLossPerCycle = 4.0 * lossFactor * maxRadius;
    double maxEffectiveExtraPerCycle =
        Math.max(effFeatureFloor, 2.0 * maxAmp - maxCornerLossPerCycle);

    int neededCycles = (int) Math.ceil(targetExtraLength / maxEffectiveExtraPerCycle);
    int cycleCount = Math.min(maxCycles, Math.max(1, neededCycles));

    double ux = vx / length;
    double uy = vy / length;
    double[] normal = resolveNormalVector(ux, uy, preferredNormal);
    double nx = normal[0];
    double ny = normal[1];

    GeometryContext ctx =
        new GeometryContext(
            startPoint,
            endPoint,
            p0,
            p1,
            length,
            ux,
            uy,
            nx,
            ny,
            baseDir,
            preferredNormal,
            effSpacing,
            constraint.singleSided(),
            cornerStyle,
            constraint.radiusPercentage(),
            fortyFiveDegreeOnly);

    // Refine cycle count against actual integer-snapped geometry when right on a cycle boundary.
    Polyline maxCheck = buildMeanderPolyline(ctx, cycleCount, maxAmp);
    if (maxCheck != null
        && (maxCheck.lengthApprox() - length) < targetExtraLength
        && cycleCount < maxCycles) {
      cycleCount++;
    } else if (cycleCount > 1) {
      Polyline minCheck = buildMeanderPolyline(ctx, cycleCount, effMinAmp);
      if (minCheck != null && (minCheck.lengthApprox() - length) > targetExtraLength) {
        cycleCount--;
      }
    }

    double targetPerCycle = targetExtraLength / cycleCount;
    double transitionTarget = (2.0 - cornerLossSlope) * effSpacing;
    double estimatedAmplitude;
    if (targetPerCycle < transitionTarget) {
      estimatedAmplitude = targetPerCycle / Math.max(0.5, 2.0 - cornerLossSlope);
    } else {
      estimatedAmplitude = (targetPerCycle + maxCornerLossPerCycle) / 2.0;
    }
    estimatedAmplitude = Math.max(effMinAmp, Math.min(maxAmp, estimatedAmplitude));

    Polyline styled =
        findBestAmplitudePolyline(
            ctx, cycleCount, effMinAmp, maxAmp, estimatedAmplitude, targetExtraLength);
    if (styled == null) {
      return null;
    }

    List<Point> result = new ArrayList<>(styled.cornerCount());
    for (int i = 0; i < styled.cornerCount(); i++) {
      Point pt = styled.corner(i);
      if (result.isEmpty() || !result.get(result.size() - 1).equals(pt)) {
        result.add(pt);
      }
    }

    return result.size() >= 2 ? result.toArray(new Point[0]) : null;
  }

  /**
   * Generates a single-sided skew tuning bump for differential pair intra-pair length equalization.
   *
   * @param startPoint starting point of straight baseline segment
   * @param endPoint ending point of straight baseline segment
   * @param skewDeficit extra length needed on this trace to match its partner
   * @param constraint meander constraints
   * @param outwardNormal normal vector pointing away from partner trace
   * @param maxClearAmplitude maximum clearance available
   * @param fortyFiveDegreeOnly if true, restricts bump to 45-degree chamfers
   * @return array of points representing the trace with the skew bump, or null if bump cannot fit
   */
  public static Point[] generateSkewBump(
      Point startPoint,
      Point endPoint,
      double skewDeficit,
      NetMeanderConstraint constraint,
      Direction outwardNormal,
      double maxClearAmplitude,
      boolean fortyFiveDegreeOnly) {
    return generateSkewBump(
        startPoint,
        endPoint,
        skewDeficit,
        constraint,
        outwardNormal,
        maxClearAmplitude,
        fortyFiveDegreeOnly,
        0.0,
        0.0);
  }

  /**
   * Generates a single-sided skew tuning bump with explicit board-scale leg-spacing and
   * feature-size floors.
   *
   * @param startPoint starting point of straight baseline segment
   * @param endPoint ending point of straight baseline segment
   * @param skewDeficit extra length needed on this trace to match its partner
   * @param constraint meander constraints
   * @param outwardNormal normal vector pointing away from partner trace
   * @param maxClearAmplitude maximum clearance available
   * @param fortyFiveDegreeOnly if true, restricts bump to 45-degree chamfers
   * @param minCenterSpacing minimum center-to-center leg spacing floor in board units
   * @param minFeatureFloor minimum manufacturing excursion floor in board units
   * @return array of points representing the trace with the skew bump, or null if bump cannot fit
   */
  public static Point[] generateSkewBump(
      Point startPoint,
      Point endPoint,
      double skewDeficit,
      NetMeanderConstraint constraint,
      Direction outwardNormal,
      double maxClearAmplitude,
      boolean fortyFiveDegreeOnly,
      double minCenterSpacing,
      double minFeatureFloor) {
    if (startPoint == null || endPoint == null || skewDeficit <= 0.0 || constraint == null) {
      return null;
    }

    CornerStyle style =
        (constraint.cornerStyle() != null) ? constraint.cornerStyle() : CornerStyle.CHAMFER;
    NetMeanderConstraint skewConstraint =
        new NetMeanderConstraint(
            constraint.minAmplitude(),
            constraint.maxAmplitude(),
            constraint.spacing(),
            style,
            constraint.radiusPercentage(),
            true);

    return generateMeander(
        startPoint,
        endPoint,
        skewDeficit,
        skewConstraint,
        outwardNormal,
        maxClearAmplitude,
        fortyFiveDegreeOnly,
        minCenterSpacing,
        minFeatureFloor);
  }

  private static double[] resolveNormalVector(double ux, double uy, Direction preferredNormal) {
    if (preferredNormal != null) {
      FloatPoint normPt = preferredNormal.getVector().toFloat();
      double normLen = Math.hypot(normPt.x, normPt.y);
      if (normLen > 0.0) {
        return new double[] {normPt.x / normLen, normPt.y / normLen};
      }
    }
    return new double[] {-uy, ux};
  }

  private static Polyline findBestAmplitudePolyline(
      GeometryContext ctx,
      int cycleCount,
      double effMinAmp,
      double maxAmp,
      double estimatedAmp,
      double targetExtraLength) {
    Polyline bestPoly = buildMeanderPolyline(ctx, cycleCount, estimatedAmp);
    double bestExtra = bestPoly != null ? bestPoly.lengthApprox() - ctx.length : -1.0;

    if (bestPoly != null && Math.abs(bestExtra - targetExtraLength) <= 1.0) {
      return bestPoly;
    }

    // Bracket tightly around estimatedAmp so 6 binary steps resolve sub-percent amplitude even when
    // maxAmp is orders of magnitude larger than the excursion needed for a small deficit.
    double lo = effMinAmp;
    double hi = maxAmp;
    if (bestPoly != null) {
      if (bestExtra < targetExtraLength) {
        lo = estimatedAmp;
        double residual = (targetExtraLength - bestExtra) / (2.0 * cycleCount);
        double probeHi =
            Math.min(maxAmp, Math.max(estimatedAmp * 1.35, estimatedAmp + residual * 1.5));
        Polyline probePoly = buildMeanderPolyline(ctx, cycleCount, probeHi);
        if (probePoly != null) {
          double probeExtra = probePoly.lengthApprox() - ctx.length;
          if (isBetterExtra(probeExtra, bestExtra, targetExtraLength)) {
            bestPoly = probePoly;
            bestExtra = probeExtra;
          }
          if (probeExtra >= targetExtraLength) {
            hi = probeHi;
          } else {
            lo = probeHi;
          }
        }
      } else {
        hi = estimatedAmp;
        double probeLo = Math.max(effMinAmp, estimatedAmp * 0.65);
        Polyline probePoly = buildMeanderPolyline(ctx, cycleCount, probeLo);
        if (probePoly != null) {
          double probeExtra = probePoly.lengthApprox() - ctx.length;
          if (isBetterExtra(probeExtra, bestExtra, targetExtraLength)) {
            bestPoly = probePoly;
            bestExtra = probeExtra;
          }
          if (probeExtra <= targetExtraLength) {
            lo = probeLo;
          } else {
            hi = probeLo;
          }
        }
      }
    }

    for (int step = 0; step < BINARY_SEARCH_STEPS && (hi - lo) > 0.25; step++) {
      double mid = 0.5 * (lo + hi);
      Polyline candidate = buildMeanderPolyline(ctx, cycleCount, mid);
      if (candidate == null) {
        lo = mid;
        continue;
      }
      double extra = candidate.lengthApprox() - ctx.length;
      if (isBetterExtra(extra, bestExtra, targetExtraLength)) {
        bestPoly = candidate;
        bestExtra = extra;
      }
      if (Math.abs(extra - targetExtraLength) <= 0.5) {
        break;
      }
      if (extra < targetExtraLength) {
        lo = mid;
      } else {
        hi = mid;
      }
    }

    return bestPoly;
  }

  private static boolean isBetterExtra(double candidateExtra, double bestExtra, double target) {
    if (candidateExtra <= 0.0) {
      return false;
    }
    if (bestExtra <= 0.0) {
      return true;
    }
    double candDiff = Math.abs(candidateExtra - target);
    double bestDiff = Math.abs(bestExtra - target);
    if (Math.abs(candDiff - bestDiff) <= 1.0) {
      return candidateExtra <= target && bestExtra > target;
    }
    return candDiff < bestDiff;
  }

  private static Polyline buildMeanderPolyline(
      GeometryContext ctx, int cycleCount, double amplitude) {
    List<Point> rawCorners = new ArrayList<>(cycleCount * 4 + 2);
    rawCorners.add(ctx.startPoint);

    if (ctx.fortyFiveDegreeOnly) {
      double scale = ctx.baseDir.isDiagonal() ? SQRT2 : 1.0;
      int spcStep = Math.max(1, (int) Math.ceil((ctx.effSpacing - 1e-9) / scale));
      int ampStep = (int) Math.round(amplitude / scale);
      if (ampStep < 1) {
        return null;
      }

      int totalSteps =
          Math.max(
              Math.abs((int) Math.round(ctx.p1.x - ctx.p0.x)),
              Math.abs((int) Math.round(ctx.p1.y - ctx.p0.y)));
      int spanSteps = (2 * cycleCount - 1) * spcStep;
      int startStep = (totalSteps - spanSteps) / 2;
      if (startStep < 1 || startStep + spanSteps >= totalSteps) {
        return null;
      }

      Direction normDir =
          (ctx.preferredNormal != null) ? ctx.preferredNormal : ctx.baseDir.turn45Degree(2);
      Vector normVector = (normDir != null) ? normDir.getVector() : null;
      int normX = (normVector != null) ? Integer.signum(((IntVector) normVector).x) : 0;
      int normY = (normVector != null) ? Integer.signum(((IntVector) normVector).y) : 1;

      Vector baseDirVector = ctx.baseDir.getVector();
      int dirX = Integer.signum(((IntVector) baseDirVector).x);
      int dirY = Integer.signum(((IntVector) baseDirVector).y);

      int x0 = (int) Math.round(ctx.p0.x);
      int y0 = (int) Math.round(ctx.p0.y);

      int offStep = startStep;
      for (int i = 0; i < cycleCount; i++) {
        int signedAmpStep = (ctx.singleSided || i % 2 == 0) ? ampStep : -ampStep;
        int b1x = x0 + offStep * dirX;
        int b1y = y0 + offStep * dirY;
        rawCorners.add(new IntPoint(b1x, b1y));
        rawCorners.add(new IntPoint(b1x + signedAmpStep * normX, b1y + signedAmpStep * normY));
        rawCorners.add(
            new IntPoint(
                b1x + signedAmpStep * normX + spcStep * dirX,
                b1y + signedAmpStep * normY + spcStep * dirY));
        rawCorners.add(new IntPoint(b1x + spcStep * dirX, b1y + spcStep * dirY));
        offStep += 2 * spcStep;
      }
    } else {
      double patternWidth = (2.0 * cycleCount - 1.0) * ctx.effSpacing;
      double currentOffset = (ctx.length - patternWidth) / 2.0;
      for (int i = 0; i < cycleCount; i++) {
        double curAmp = amplitude * (ctx.singleSided ? 1.0 : ((i % 2 == 0) ? 1.0 : -1.0));
        double b1x = ctx.p0.x + currentOffset * ctx.ux;
        double b1y = ctx.p0.y + currentOffset * ctx.uy;
        double k1x = b1x + curAmp * ctx.nx;
        double k1y = b1y + curAmp * ctx.ny;
        double k2x = k1x + ctx.effSpacing * ctx.ux;
        double k2y = k1y + ctx.effSpacing * ctx.uy;
        double b2x = b1x + ctx.effSpacing * ctx.ux;
        double b2y = b1y + ctx.effSpacing * ctx.uy;

        rawCorners.add(new IntPoint((int) Math.round(b1x), (int) Math.round(b1y)));
        rawCorners.add(new IntPoint((int) Math.round(k1x), (int) Math.round(k1y)));
        rawCorners.add(new IntPoint((int) Math.round(k2x), (int) Math.round(k2y)));
        rawCorners.add(new IntPoint((int) Math.round(b2x), (int) Math.round(b2y)));

        currentOffset += 2.0 * ctx.effSpacing;
      }
    }

    rawCorners.add(ctx.endPoint);

    double radius =
        Math.min(ctx.effSpacing * 0.4, amplitude * 0.4) * (ctx.radiusPercentage / 100.0);
    Polyline rawPolyline = new Polyline(rawCorners.toArray(new Point[0]));
    return PolylineFillet.filletPolyline(
        rawPolyline, ctx.cornerStyle, radius, ctx.fortyFiveDegreeOnly);
  }

  private record GeometryContext(
      Point startPoint,
      Point endPoint,
      FloatPoint p0,
      FloatPoint p1,
      double length,
      double ux,
      double uy,
      double nx,
      double ny,
      Direction baseDir,
      Direction preferredNormal,
      double effSpacing,
      boolean singleSided,
      CornerStyle cornerStyle,
      double radiusPercentage,
      boolean fortyFiveDegreeOnly) {}
}
