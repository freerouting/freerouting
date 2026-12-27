package app.freerouting.board.signalintegrity.model;

/**
 * Immutable coordinate-space descriptor and overflow-safe bounds helpers for Tier 0 physics
 * queries.
 *
 * <p>Operates purely in primitive {@code long}/{@code double} values so downstream tiers stay
 * independent of {@code BasicBoard} and {@code IntBox} integer-wrap hazards.
 */
public record BoardCoordSpace(double unitsPerMm, long originX, long originY, long maxX, long maxY) {

  /** Compact constructor normalizing invalid resolution values to {@code 1.0}. */
  public BoardCoordSpace {
    if (!Double.isFinite(unitsPerMm) || unitsPerMm <= 0.0) {
      unitsPerMm = 1.0;
    }
    if (maxX < originX) {
      maxX = originX;
    }
    if (maxY < originY) {
      maxY = originY;
    }
  }

  /** Converts a distance in internal board units to millimeters. */
  public double toMm(double boardUnits) {
    return boardUnits / unitsPerMm;
  }

  /** Converts a distance in millimeters to internal board units. */
  public double toBoardUnits(double mm) {
    return mm * unitsPerMm;
  }

  /**
   * Clamps a {@code long} coordinate safely into {@code [Integer.MIN_VALUE, Integer.MAX_VALUE]}.
   */
  public static int clampToInt(long value) {
    if (value <= Integer.MIN_VALUE) {
      return Integer.MIN_VALUE;
    }
    if (value >= Integer.MAX_VALUE) {
      return Integer.MAX_VALUE;
    }
    return (int) value;
  }

  /**
   * Clamps a {@code double} coordinate safely into {@code [Integer.MIN_VALUE, Integer.MAX_VALUE]}.
   */
  public static int clampToInt(double value) {
    if (Double.isNaN(value)) {
      return 0;
    }
    if (value <= Integer.MIN_VALUE) {
      return Integer.MIN_VALUE;
    }
    if (value >= Integer.MAX_VALUE) {
      return Integer.MAX_VALUE;
    }
    return (int) value;
  }

  /**
   * Computes an axis-aligned bounding-box distance squared check in {@code double} precision to
   * reject pairs separated by more than {@code maxDistance} without {@code int} overflow.
   */
  public static boolean boxesWithinDistance(
      long aMinX,
      long aMinY,
      long aMaxX,
      long aMaxY,
      long bMinX,
      long bMinY,
      long bMaxX,
      long bMaxY,
      double maxDistance) {
    double dx = 0.0;
    if (aMaxX < bMinX) {
      dx = (double) bMinX - aMaxX;
    } else if (bMaxX < aMinX) {
      dx = (double) aMinX - bMaxX;
    }
    double dy = 0.0;
    if (aMaxY < bMinY) {
      dy = (double) bMinY - aMaxY;
    } else if (bMaxY < aMinY) {
      dy = (double) aMinY - bMaxY;
    }
    return (dx * dx) + (dy * dy) <= maxDistance * maxDistance;
  }

  /**
   * Returns {@code true} when two closed integer layer intervals {@code [a0, a1]} and {@code [b0,
   * b1]} overlap.
   */
  public static boolean spansOverlap(int aFirst, int aLast, int bFirst, int bLast) {
    return aFirst <= bLast && bFirst <= aLast;
  }
}
