package app.freerouting.rules;

import java.util.OptionalDouble;

/**
 * Conductor-backed coplanar waveguide: a microstrip with ground copper on both sides and a ground
 * plane below. The formulas follow the usual elliptic-integral model with a copper-thickness
 * correction. Lengths use one unit throughout. The complete elliptic integral of the first kind is
 * evaluated by the arithmetic-geometric mean.
 *
 * <p>The model assumes ground on both sides of the whole trace. A wide gap makes the closed form
 * overestimate the impedance, so the result is the smaller of that value and the microstrip
 * impedance of the same width. Ground beside a trace cannot raise its impedance.
 */
public final class CoplanarWaveguideSolver {

  private CoplanarWaveguideSolver() {}

  /**
   * Characteristic impedance in ohms, or empty when the thickness-corrected gap is not clearly
   * positive and the formula is not valid.
   */
  public static OptionalDouble impedanceOhm(
      double width, double gap, double height, double er, double thickness) {
    if (!validInputs(width, gap, height, er, thickness)) {
      return OptionalDouble.empty();
    }
    double correctedGap = correctedGap(width, gap, thickness);
    if (!clearlyPositive(correctedGap, gap, thickness)) {
      return OptionalDouble.empty();
    }
    double coplanar = coplanarImpedance(width, gap, height, er, thickness, correctedGap);
    double microstrip = microstripImpedance(width, height, er, thickness);
    return OptionalDouble.of(Math.min(coplanar, microstrip));
  }

  /**
   * Trace width for a target impedance. Empty when the gap is not valid for the formula, or when
   * the target cannot be reached between the search limits.
   */
  public static OptionalDouble widthForImpedance(
      double targetOhm,
      double gap,
      double height,
      double er,
      double thickness,
      double minWidth,
      double maxWidth) {
    if (!Double.isFinite(targetOhm) || targetOhm <= 0.0 || !(maxWidth > minWidth)) {
      return OptionalDouble.empty();
    }
    OptionalDouble narrow = impedanceOhm(minWidth, gap, height, er, thickness);
    OptionalDouble wide = impedanceOhm(maxWidth, gap, height, er, thickness);
    if (narrow.isEmpty() || wide.isEmpty()) {
      return OptionalDouble.empty();
    }
    if (narrow.getAsDouble() < targetOhm || wide.getAsDouble() > targetOhm) {
      return OptionalDouble.empty();
    }
    double lo = minWidth;
    double hi = maxWidth;
    for (int i = 0; i < 60; i++) {
      double mid = 0.5 * (lo + hi);
      OptionalDouble z = impedanceOhm(mid, gap, height, er, thickness);
      if (z.isEmpty()) {
        return OptionalDouble.empty();
      }
      if (z.getAsDouble() > targetOhm) {
        lo = mid;
      } else {
        hi = mid;
      }
    }
    return OptionalDouble.of(0.5 * (lo + hi));
  }

  /** Microstrip impedance used as the upper bound of the coplanar result. */
  public static double microstripImpedance(
      double width, double height, double er, double thickness) {
    StackupProfile profile = new StackupProfile("coplanar-bound", height, er, thickness);
    return ImpedanceSolver.computeMicrostripZ0(width, profile);
  }

  private static boolean validInputs(
      double width, double gap, double height, double er, double thickness) {
    return positive(width)
        && positive(gap)
        && positive(height)
        && positive(thickness)
        && Double.isFinite(er)
        && er >= 1.0;
  }

  private static boolean positive(double value) {
    return Double.isFinite(value) && value > 0.0;
  }

  private static double correctedGap(double width, double gap, double thickness) {
    return gap - 0.5 * thicknessCorrection(width, thickness);
  }

  private static boolean clearlyPositive(double correctedGap, double gap, double thickness) {
    double margin = 1.0e-6 * Math.max(gap, thickness);
    return correctedGap > margin;
  }

  private static double coplanarImpedance(
      double width, double gap, double height, double er, double thickness, double correctedGap) {
    double delta = thicknessCorrection(width, thickness);
    double width2 = width + delta;
    double k0 = width / (width + 2.0 * gap);
    double k = width2 / (width2 + 2.0 * correctedGap);
    double k3 =
        Math.tanh(Math.PI * width2 / (4.0 * height))
            / Math.tanh(Math.PI * (width2 + 2.0 * correctedGap) / (4.0 * height));
    double q = ratio(k3) / ratio(k);
    double e1 = (1.0 + er * q) / (1.0 + q);
    double ee = e1 - 0.7 * (e1 - 1.0) * (thickness / gap) / (ratio(k0) + 0.7 * thickness / gap);
    return 60.0 * Math.PI / Math.sqrt(ee) / (ratio(k) + ratio(k3));
  }

  private static double thicknessCorrection(double width, double thickness) {
    return (1.25 * thickness / Math.PI) * (1.0 + Math.log(4.0 * Math.PI * width / thickness));
  }

  /** {@code K(x) / K(sqrt(1 - x^2))}. */
  static double ratio(double modulus) {
    return ellipticK(modulus) / ellipticK(Math.sqrt(Math.max(0.0, 1.0 - modulus * modulus)));
  }

  /** Complete elliptic integral of the first kind, by the arithmetic-geometric mean. */
  static double ellipticK(double modulus) {
    if (!(modulus >= 0.0) || modulus >= 1.0) {
      return modulus >= 1.0 ? Double.POSITIVE_INFINITY : Double.NaN;
    }
    double a = 1.0;
    double b = Math.sqrt(1.0 - modulus * modulus);
    for (int i = 0; i < 20; i++) {
      double nextA = 0.5 * (a + b);
      double nextB = Math.sqrt(a * b);
      a = nextA;
      b = nextB;
      if (Math.abs(a - b) <= 1.0e-15 * a) {
        break;
      }
    }
    return Math.PI / (2.0 * a);
  }
}
