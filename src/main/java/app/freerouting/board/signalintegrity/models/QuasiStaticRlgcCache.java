package app.freerouting.board.signalintegrity.models;

import app.freerouting.board.signalintegrity.models.ParasiticSummary.CrossSectionResult;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;

/**
 * Thread-confined, fixed-size direct-mapped primitive cache for closed-form quasi-static microstrip
 * / stripline {@code Z0} and edge-coupling estimates.
 *
 * <p><b>Thread-safety contract:</b> Mutates parallel primitive arrays without locks; create one
 * instance per job/worker thread. Never share a mutable instance across concurrent workers.
 *
 * <p><b>Key packing & overflow safety:</b> Quantizes {@code (stripline:1 | heightUm:15 | widthUm:16
 * | gapUm:16 | erScaled:16)} into a {@code long} with a separate {@code boolean[] valid} sentinel.
 * Non-finite, non-positive, or out-of-range dimensions bypass the cache and compute directly rather
 * than saturating into a colliding bucket.
 */
public final class QuasiStaticRlgcCache {

  /** Fixed slot count (~128 KB total for keys, values, and validity flags). */
  public static final int MAX_ENTRIES = 4096;

  private static final int INDEX_MASK = MAX_ENTRIES - 1;
  private static final double MAX_HEIGHT_UM = 32_767.0;
  private static final double MAX_WIDTH_OR_GAP_UM = 65_535.0;
  private static final double ER_SCALE = 100.0;
  private static final double MAX_ER = 655.35;
  private static final double ETA0_OHMS = 376.7303135; // free-space impedance sqrt(mu0 / eps0)
  private static final double ETA0_OVER_2PI = 59.9584916; // ETA0 / (2 * pi) ohms

  private final long[] keys = new long[MAX_ENTRIES];
  private final double[] z0Values = new double[MAX_ENTRIES];
  private final double[] kValues = new double[MAX_ENTRIES];
  private final boolean[] valid = new boolean[MAX_ENTRIES];
  private int hits;
  private int misses;
  private int bypasses;

  /**
   * Computes (or returns cached) quasi-static {@code Z0} and normalized edge coupling for a single
   * cross-section. Returns {@link DataFidelity#UNAVAILABLE} when inputs are non-finite or {@code <=
   * 0}.
   */
  public CrossSectionResult evaluate(
      boolean stripline, double heightUm, double widthUm, double gapUm, double er) {
    if (!isPositiveFinite(heightUm) || !isPositiveFinite(widthUm) || !isPositiveFinite(er)) {
      this.bypasses++;
      return new CrossSectionResult(0.0, 0.0, DataFidelity.UNAVAILABLE);
    }
    double safeGapUm = (Double.isFinite(gapUm) && gapUm >= 0.0) ? gapUm : Double.NaN;
    if (Double.isNaN(safeGapUm)) {
      this.bypasses++;
      return new CrossSectionResult(0.0, 0.0, DataFidelity.UNAVAILABLE);
    }

    if (heightUm > MAX_HEIGHT_UM
        || widthUm > MAX_WIDTH_OR_GAP_UM
        || safeGapUm > MAX_WIDTH_OR_GAP_UM
        || er > MAX_ER) {
      this.bypasses++;
      return computeDirect(stripline, heightUm, widthUm, safeGapUm, er);
    }

    long key = packKey(stripline, heightUm, widthUm, safeGapUm, er);
    int slot = mixHash(key) & INDEX_MASK;
    if (this.valid[slot] && this.keys[slot] == key) {
      this.hits++;
      return new CrossSectionResult(
          this.z0Values[slot], this.kValues[slot], DataFidelity.CALIBRATED);
    }

    this.misses++;
    CrossSectionResult computed = computeDirect(stripline, heightUm, widthUm, safeGapUm, er);
    this.keys[slot] = key;
    this.z0Values[slot] = computed.z0Ohms();
    this.kValues[slot] = computed.couplingCoeff();
    this.valid[slot] = true;
    return computed;
  }

  /** Computes the dimensionless Lorentzian coupling decay {@code 1 / (1 + (s / ref)^2)}. */
  public static double lorentzianDecay(double spacing, double refScale) {
    if (!Double.isFinite(spacing) || !Double.isFinite(refScale) || refScale <= 0.0) {
      return 0.0;
    }
    double s = Math.max(0.0, spacing);
    double ratio = s / refScale;
    if (ratio > 1e8) {
      return 0.0;
    }
    return 1.0 / (1.0 + ratio * ratio);
  }

  /**
   * Computes quarter-wave via stub resonance frequency in GHz ({@code 299.792458 / (4 * L_mm *
   * sqrt(er))}), or {@code null} if {@code stubLengthMm} or {@code er} is absent, non-positive, or
   * non-finite.
   *
   * <p>Uses bulk substrate relative permittivity {@code er} rather than outer-layer microstrip
   * {@code er_eff} because a vertical via barrel stub is surrounded by the internal dielectric.
   */
  public static Double stubResonanceGhz(Double stubLengthMm, double er) {
    if (stubLengthMm == null
        || !Double.isFinite(stubLengthMm)
        || stubLengthMm <= 0.0
        || !Double.isFinite(er)
        || er <= 0.0) {
      return null;
    }
    return 299.792458 / (4.0 * stubLengthMm * Math.sqrt(er));
  }

  public int hits() {
    return this.hits;
  }

  public int misses() {
    return this.misses;
  }

  public int bypasses() {
    return this.bypasses;
  }

  private static CrossSectionResult computeDirect(
      boolean stripline, double heightUm, double widthUm, double gapUm, double er) {
    double ratio = widthUm / heightUm;
    double z0;
    if (stripline) {
      // Closed-form symmetric stripline approximation
      z0 =
          (ETA0_OVER_2PI / Math.sqrt(er))
              * Math.log(
                  1.0 + (4.0 * heightUm) / (0.67 * Math.PI * (0.8 * widthUm + heightUm * 0.05)));
    } else {
      // Hammerstad-Jensen style microstrip effective permittivity & Z0 approximation
      double erEff =
          0.5 * (er + 1.0) + 0.5 * (er - 1.0) / Math.sqrt(1.0 + 12.0 / Math.max(1e-6, ratio));
      if (ratio <= 1.0) {
        z0 =
            (ETA0_OVER_2PI / Math.sqrt(erEff))
                * Math.log((8.0 / Math.max(1e-6, ratio)) + 0.25 * ratio);
      } else {
        z0 = (ETA0_OHMS / Math.sqrt(erEff)) / (ratio + 1.393 + 0.667 * Math.log(ratio + 1.444));
      }
    }
    if (!Double.isFinite(z0) || z0 <= 0.0) {
      return new CrossSectionResult(0.0, 0.0, DataFidelity.UNAVAILABLE);
    }
    double kCouple = lorentzianDecay(gapUm, heightUm);
    return new CrossSectionResult(z0, kCouple, DataFidelity.CALIBRATED);
  }

  private static long packKey(
      boolean stripline, double heightUm, double widthUm, double gapUm, double er) {
    long modeBit = stripline ? 1L : 0L;
    long hBucket = Math.round(heightUm) & 0x7FFFL;
    long wBucket = Math.round(widthUm) & 0xFFFFL;
    long gBucket = Math.round(gapUm) & 0xFFFFL;
    long erBucket = Math.max(1L, Math.round(er * ER_SCALE)) & 0xFFFFL;
    return (modeBit << 63) | (hBucket << 48) | (wBucket << 32) | (gBucket << 16) | erBucket;
  }

  private static int mixHash(long k) {
    long h = k ^ (k >>> 33);
    h *= 0xff51afd7ed558ccdL;
    h ^= h >>> 33;
    h *= 0xc4ceb9fe1a85ec53L;
    h ^= h >>> 33;
    return (int) (h ^ (h >>> 32));
  }

  private static boolean isPositiveFinite(double v) {
    return Double.isFinite(v) && v > 0.0;
  }
}
