package app.freerouting.rules;

import java.util.Objects;

/**
 * Closed-form IPC-2141 / Hammerstad-Jensen microstrip and edge-coupled differential-pair impedance
 * solver. Operates purely on physical micrometers and ohms with zero board or GUI dependencies.
 */
public final class ImpedanceSolver {

  private static final double MIN_PHYSICAL_WIDTH_UM = 25.0;
  private static final double MAX_PHYSICAL_WIDTH_UM = 5000.0;

  private ImpedanceSolver() {}

  /**
   * Solved physical geometry for a differential pair or single-ended trace.
   *
   * @param traceWidthUm trace width in micrometers
   * @param coupledGapUm edge-to-edge gap between differential legs in micrometers (0 for single)
   * @param achievedOhms resulting impedance at the solved (possibly DRC-clamped) geometry
   * @param clampedToDrc true if the board's minimum trace width or clearance forced clamping
   */
  public record SolvedGeometry(
      double traceWidthUm, double coupledGapUm, double achievedOhms, boolean clampedToDrc) {}

  /**
   * Computes single-ended microstrip characteristic impedance {@code Z0} in ohms using
   * Hammerstad-Jensen / IPC-2141 with finite copper thickness {@code T}.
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
    double lo = floorW;
    double hi = MAX_PHYSICAL_WIDTH_UM;

    if (computeMicrostripZ0(lo, stackup) < targetZ0Ohms) {
      // Even at minimum allowed width, impedance is already below target.
      return new SolvedGeometry(lo, 0.0, computeMicrostripZ0(lo, stackup), true);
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
    boolean clamped =
        solvedW < floorW + 1e-6
            && minWidthUm > 0.0
            && Math.abs(computeMicrostripZ0(solvedW, stackup) - targetZ0Ohms) > 1.0;
    return new SolvedGeometry(solvedW, 0.0, computeMicrostripZ0(solvedW, stackup), clamped);
    double achieved = computeMicrostripZ0(solvedW, stackup);
    boolean clamped = Math.abs(achieved - targetZ0Ohms) > 1.0;
    return new SolvedGeometry(solvedW, 0.0, achieved, clamped);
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

    double lo = floorW;
    double hi = MAX_PHYSICAL_WIDTH_UM;
    double floorOhms = computeDiffImpedanceOhms(lo, gap, stackup);
    if (floorOhms < targetZdiffOhms) {
      // Widening gap slightly reduces coupling and raises Zdiff toward target if possible.
      double widerGap = Math.max(gap, Math.min(2.0 * floorGap, 2.0 * stackup.dielectricHeightUm()));
      if (computeDiffImpedanceOhms(lo, widerGap, stackup) >= targetZdiffOhms) {
        gap = Math.round(widerGap * 10.0) / 10.0;
      } else {
        double achieved = computeDiffImpedanceOhms(lo, widerGap, stackup);
        return new SolvedGeometry(lo, Math.round(widerGap * 10.0) / 10.0, achieved, true);
      }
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
    boolean clamped = Math.abs(achieved - targetZdiffOhms) > 2.0;
    return new SolvedGeometry(solvedW, gap, achieved, clamped);
  }
}
