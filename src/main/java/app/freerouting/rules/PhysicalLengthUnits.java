package app.freerouting.rules;

import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;

/**
 * Conversion helpers between canonical physical nanometers ({@code long} nm), millimeters, and
 * internal board coordinate units.
 *
 * <p>Physical rule interfaces speak {@code long} nanometers so callers remain independent of DSN
 * file resolution, while existing board-unit rule records continue to operate without churn.
 */
public final class PhysicalLengthUnits {

  /** Nanometers per micrometer. */
  public static final long NM_PER_UM = 1_000L;

  /** Nanometers per millimeter. */
  public static final long NM_PER_MM = 1_000_000L;

  /** Millimeters per centimeter. */
  public static final double MM_PER_CM = 10.0;

  private PhysicalLengthUnits() {}

  /**
   * Converts propagation delay in picoseconds to physical nanometers given a unit delay in {@code
   * ps/cm}. Returns {@code 0L} if either input is non-finite or non-positive.
   */
  public static long psToNm(double picoseconds, double psPerCm) {
    if (!Double.isFinite(picoseconds)
        || picoseconds <= 0.0
        || !Double.isFinite(psPerCm)
        || psPerCm <= 0.0) {
      return 0L;
    }
    double mm = (picoseconds / psPerCm) * MM_PER_CM;
    return mmToNm(mm);
  }

  /**
   * Converts physical nanometers to propagation delay in picoseconds given a unit delay in {@code
   * ps/cm}. Returns {@code 0.0} if either input is non-finite or non-positive.
   */
  public static double nmToPs(long nanometers, double psPerCm) {
    if (nanometers <= 0L || !Double.isFinite(psPerCm) || psPerCm <= 0.0) {
      return 0.0;
    }
    return mmToPs(nmToMm(nanometers), psPerCm);
  }

  /**
   * Converts physical millimeters to propagation delay in picoseconds given a unit delay in {@code
   * ps/cm}. Returns {@code 0.0} if either input is non-finite or non-positive.
   */
  public static double mmToPs(double millimeters, double psPerCm) {
    if (!Double.isFinite(millimeters)
        || millimeters <= 0.0
        || !Double.isFinite(psPerCm)
        || psPerCm <= 0.0) {
      return 0.0;
    }
    return (millimeters / MM_PER_CM) * psPerCm;
  }

  /**
   * Converts propagation delay in picoseconds to physical millimeters given a unit delay in {@code
   * ps/cm}. Returns {@code 0.0} if either input is non-finite or non-positive.
   */
  public static double psToMm(double picoseconds, double psPerCm) {
    if (!Double.isFinite(picoseconds)
        || picoseconds <= 0.0
        || !Double.isFinite(psPerCm)
        || psPerCm <= 0.0) {
      return 0.0;
    }
    return (picoseconds / psPerCm) * MM_PER_CM;
  }

  /**
   * Converts phase in degrees at {@code frequencyHz} to propagation delay in picoseconds. Returns
   * {@code 0.0} if either input is non-finite or non-positive.
   */
  public static double phaseDegToPs(double degrees, double frequencyHz) {
    if (!Double.isFinite(degrees)
        || degrees <= 0.0
        || !Double.isFinite(frequencyHz)
        || frequencyHz <= 0.0) {
      return 0.0;
    }
    return (degrees / 360.0) * (1.0e12 / frequencyHz);
  }

  /**
   * Converts propagation delay in picoseconds to phase in degrees at {@code frequencyHz}. Returns
   * {@code 0.0} if either input is non-finite or non-positive.
   */
  public static double psToPhaseDeg(double picoseconds, double frequencyHz) {
    if (!Double.isFinite(picoseconds)
        || picoseconds <= 0.0
        || !Double.isFinite(frequencyHz)
        || frequencyHz <= 0.0) {
      return 0.0;
    }
    return picoseconds * 1.0e-12 * frequencyHz * 360.0;
  }

  /** Converts physical nanometers to millimeters. */
  public static double nmToMm(long nanometers) {
    return nanometers / (double) NM_PER_MM;
  }

  /** Converts millimeters to rounded physical nanometers (clamped to {@code >= 0} if negative). */
  public static long mmToNm(double millimeters) {
    if (!Double.isFinite(millimeters) || millimeters <= 0.0) {
      return 0L;
    }
    return Math.round(millimeters * NM_PER_MM);
  }

  /**
   * Converts physical nanometers to internal board coordinate units using {@code communication}.
   * Falls back to 0.1-micrometer board units (1 nm = 0.01 board units) if {@code communication} is
   * null.
   */
  public static double nmToBoard(long nanometers, Communication communication) {
    if (nanometers <= 0L) {
      return 0.0;
    }
    if (communication != null) {
      return communication.physicalToBoard(nanometers / (double) NM_PER_UM, Unit.UM);
    }
    return nanometers / 100.0;
  }

  /**
   * Converts physical nanometers to internal board coordinate units using an explicit {@code
   * mmToBoardScale} multiplier.
   */
  public static double nmToBoard(long nanometers, double mmToBoardScale) {
    if (nanometers <= 0L) {
      return 0.0;
    }
    double scale = (Double.isFinite(mmToBoardScale) && mmToBoardScale > 0.0) ? mmToBoardScale : 1.0;
    return nmToMm(nanometers) * scale;
  }

  /**
   * Converts internal board coordinate units to physical nanometers using {@code communication}.
   */
  public static long boardToNm(double boardUnits, Communication communication) {
    if (!Double.isFinite(boardUnits) || boardUnits <= 0.0) {
      return 0L;
    }
    if (communication != null) {
      double umResolution = communication.getResolution(Unit.UM);
      if (Double.isFinite(umResolution) && umResolution > 0.0) {
        return Math.round((boardUnits / umResolution) * NM_PER_UM);
      }
    }
    return Math.round(boardUnits * 100.0);
  }

  /** Converts internal board coordinate units to millimeters using {@code communication}. */
  public static double boardToMm(double boardUnits, Communication communication) {
    if (!Double.isFinite(boardUnits) || boardUnits == 0.0) {
      return 0.0;
    }
    if (communication != null) {
      double mmResolution = communication.getResolution(Unit.MM);
      if (Double.isFinite(mmResolution) && mmResolution > 0.0) {
        return boardUnits / mmResolution;
      }
    }
    return boardUnits / 10_000.0;
  }

  /** Converts millimeters to internal board coordinate units using {@code communication}. */
  public static double mmToBoard(double millimeters, Communication communication) {
    if (!Double.isFinite(millimeters) || millimeters <= 0.0) {
      return 0.0;
    }
    if (communication != null) {
      return communication.physicalToBoard(millimeters, Unit.MM);
    }
    return millimeters * 10_000.0;
  }
}
