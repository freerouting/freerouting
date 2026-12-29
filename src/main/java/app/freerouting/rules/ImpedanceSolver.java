package app.freerouting.rules;

import java.util.Objects;

/**
 * Closed-form Hammerstad-Jensen microstrip and edge-coupled differential-pair impedance solver.
 * Operates purely on physical micrometers and ohms with zero board or GUI dependencies.
 *
 * <p>The microstrip formulas used here follow Hammerstad-Jensen with a finite-copper thickness
 * correction. They are treated as valid for {@code 0.05 <= W/h <= 20}, {@code T/h <= 0.2} and
 * {@code 1 <= er <= 20}. The search width is limited to that {@code W/h} range rather than a fixed
 * 5 mm cap, so thick substrates and low impedances can still be solved. Outside the range the
 * solver returns the impedance achieved at the nearest valid width and reports that the target is
 * not reachable. Inner-layer stripline is not modelled.
 */
public final class ImpedanceSolver {

  private static final double MIN_PHYSICAL_WIDTH_UM = 25.0;

  /** Lower end of the documented {@code W/h} validity range. */
  public static final double MIN_WIDTH_OVER_HEIGHT = 0.05;

  /** Upper end of the documented {@code W/h} validity range. */
  public static final double MAX_WIDTH_OVER_HEIGHT = 20.0;

  private ImpedanceSolver() {}

  /**
   * Solved physical geometry for a differential pair or single-ended trace.
   *
   * @param traceWidthUm trace width in micrometers
   * @param coupledGapUm edge-to-edge gap between differential legs in micrometers (0 for single)
   * @param achievedOhms resulting impedance at the solved (possibly limited) geometry
   * @param clampedToDrc true if the board's minimum trace width or clearance forced clamping
   * @param targetReachable false when the target cannot be reached at the narrow or wide limit
   */
  public record SolvedGeometry(
      double traceWidthUm,
      double coupledGapUm,
      double achievedOhms,
      boolean clampedToDrc,
      boolean targetReachable) {

    /** Compatibility constructor: a solution is reachable unless it was clamped to DRC. */
    public SolvedGeometry(
        double traceWidthUm, double coupledGapUm, double achievedOhms, boolean clampedToDrc) {
      this(traceWidthUm, coupledGapUm, achievedOhms, clampedToDrc, !clampedToDrc);
    }
  }

  /**
   * Computes single-ended microstrip characteristic impedance {@code Z0} in ohms using
   * Hammerstad-Jensen with finite copper thickness {@code T}.
   */
  public static double computeMicrostripZ0(double widthUm, StackupProfile stackup) {
    Objects.requireNonNull(stackup, "stackup cannot be null");
    double w = Math.max(1.0, widthUm);
    double h = stackup.dielectricHeightUm();
    double t = stackup.copperThicknessUm();
    double er = stackup.er();

    // Effective width accounting for copper thickness (IPC-2141 / Bahl).
    double effWidth =
        w + (t / Math.PI) * (1.0 + Math.log(4.0 * Math.E / Math.hypot(t / h, 1.0 / (w / t + 1.1))));
    double u = effWidth / h;
    double erEff = 0.5 * (er + 1.0) + 0.5 * (er - 1.0) * Math.pow(1.0 + 12.0 / u, -0.5);
    if (u < 1.0) {
      erEff += 0.5 * (er - 1.0) * 0.04 * (1.0 - u) * (1.0 - u);
    }

    double z0Free =
        u <= 1.0
            ? 60.0 * Math.log(8.0 / u + 0.25 * u)
            : 120.0 * Math.PI / (u + 1.393 + 0.667 * Math.log(u + 1.444));
    return z0Free / Math.sqrt(Math.max(1.0, erEff));
  }

  /**
   * Computes edge-coupled microstrip differential impedance {@code Zdiff} in ohms for a given width
   * and edge-to-edge gap.
   */
  public static double computeDiffImpedanceOhms(
      double widthUm, double gapUm, StackupProfile stackup) {
    double z0 = computeMicrostripZ0(widthUm, stackup);
    double gapOverH = Math.max(0.05, gapUm) / stackup.dielectricHeightUm();
    double coupling = 1.0 - 0.48 * Math.exp(-0.96 * gapOverH);
    return 2.0 * z0 * Math.max(0.25, coupling);
  }

  /**
   * Solves single-ended microstrip trace width {@code W} for a target {@code Z0} (e.g. 50 Ω),
   * clamping to {@code minWidthUm} if the board's rules disallow narrower traces.
   */
  public static SolvedGeometry solveSingleEnded(
      double targetZ0Ohms, StackupProfile stackup, double minWidthUm) {
    Objects.requireNonNull(stackup, "stackup cannot be null");
    if (!Double.isFinite(targetZ0Ohms) || targetZ0Ohms <= 0.0) {
      throw new IllegalArgumentException("targetZ0Ohms must be positive: " + targetZ0Ohms);
    }
    double floorW = Math.max(MIN_PHYSICAL_WIDTH_UM, minWidthUm);
    double hi = maxSearchWidthUm(stackup, floorW);
    double lo = Math.min(floorW, hi);

    double floorOhms = computeMicrostripZ0(lo, stackup);
    if (floorOhms < targetZ0Ohms) {
      // Narrowest allowed width is already below the target impedance.
      boolean drcFloor = minWidthUm > MIN_PHYSICAL_WIDTH_UM;
      return new SolvedGeometry(lo, 0.0, floorOhms, drcFloor, false);
    }
    double wideOhms = computeMicrostripZ0(hi, stackup);
    if (wideOhms > targetZ0Ohms) {
      // Even the widest valid trace is still above the target impedance.
      return new SolvedGeometry(hi, 0.0, wideOhms, false, false);
    }
    for (int iter = 0; iter < 48; iter++) {
      double mid = 0.5 * (lo + hi);
      double midOhms = computeMicrostripZ0(mid, stackup);
      if (midOhms > targetZ0Ohms) {
        lo = mid;
      } else {
        hi = mid;
      }
    }
    double solvedW = Math.round(0.5 * (lo + hi) * 10.0) / 10.0;
    double achieved = computeMicrostripZ0(solvedW, stackup);
    boolean reachable = Math.abs(achieved - targetZ0Ohms) <= 1.0;
    boolean clamped =
        solvedW < floorW + 1e-6 && minWidthUm > 0.0 && Math.abs(achieved - targetZ0Ohms) > 1.0;
    return new SolvedGeometry(solvedW, 0.0, achieved, clamped, reachable && !clamped);
  }

  /**
   * Solves edge-coupled differential-pair trace width {@code W} and gap {@code S} for a target
   * {@code Zdiff} (e.g. 90 Ω USB or 100 Ω Ethernet/PCIe), respecting DRC floors.
   */
  public static SolvedGeometry solveEdgeCoupledDiffPair(
      double targetZdiffOhms,
      StackupProfile stackup,
      double minTraceWidthUm,
      double minClearanceUm) {
    Objects.requireNonNull(stackup, "stackup cannot be null");
    if (!Double.isFinite(targetZdiffOhms) || targetZdiffOhms <= 0.0) {
      throw new IllegalArgumentException("targetZdiffOhms must be positive: " + targetZdiffOhms);
    }

    double floorW = Math.max(MIN_PHYSICAL_WIDTH_UM, minTraceWidthUm);
    double floorGap = Math.max(MIN_PHYSICAL_WIDTH_UM, minClearanceUm);

    // Choose a practical edge-coupled gap >= DRC floor and proportional to dielectric height.
    double gap = Math.max(floorGap, Math.min(250.0, 0.8 * stackup.dielectricHeightUm()));
    gap = Math.round(gap * 10.0) / 10.0;

    double hi = maxSearchWidthUm(stackup, floorW);
    double lo = Math.min(floorW, hi);
    double floorOhms = computeDiffImpedanceOhms(lo, gap, stackup);
    if (floorOhms < targetZdiffOhms) {
      // Widening gap slightly reduces coupling and raises Zdiff toward target if possible.
      double widerGap = Math.max(gap, Math.min(2.0 * floorGap, 2.0 * stackup.dielectricHeightUm()));
      if (computeDiffImpedanceOhms(lo, widerGap, stackup) >= targetZdiffOhms) {
        gap = Math.round(widerGap * 10.0) / 10.0;
      } else {
        double achieved = computeDiffImpedanceOhms(lo, widerGap, stackup);
        return new SolvedGeometry(lo, Math.round(widerGap * 10.0) / 10.0, achieved, true, false);
      }
    }

    double wideOhms = computeDiffImpedanceOhms(hi, gap, stackup);
    if (wideOhms > targetZdiffOhms) {
      return new SolvedGeometry(hi, gap, wideOhms, false, false);
    }

    for (int iter = 0; iter < 48; iter++) {
      double mid = 0.5 * (lo + hi);
      double midOhms = computeDiffImpedanceOhms(mid, gap, stackup);
      if (midOhms > targetZdiffOhms) {
        lo = mid;
      } else {
        hi = mid;
      }
    }
    double solvedW = Math.round(0.5 * (lo + hi) * 10.0) / 10.0;
    double achieved = computeDiffImpedanceOhms(solvedW, gap, stackup);
    boolean reachable = Math.abs(achieved - targetZdiffOhms) <= 2.0;
    boolean clamped = !reachable;
    return new SolvedGeometry(solvedW, gap, achieved, clamped && minTraceWidthUm > 0.0, reachable);
  }

  /**
   * Widest trace the solver will consider: the documented {@code W/h} limit, and never below the
   * DRC floor.
   */
  static double maxSearchWidthUm(StackupProfile stackup, double floorW) {
    double validityMax = MAX_WIDTH_OVER_HEIGHT * stackup.dielectricHeightUm();
    return Math.max(floorW, validityMax);
  }
}
