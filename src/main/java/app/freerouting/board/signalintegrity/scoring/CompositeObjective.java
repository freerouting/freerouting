package app.freerouting.board.signalintegrity.scoring;

import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CopperDensityField;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CouplingScore;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DiscontinuityReport;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ReturnPathRisk;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ViaParasiticModel;
import app.freerouting.datastructures.Stoppable;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Stateless, deterministic, thread-safe Tier 3 composite SI/DFM objective evaluator.
 *
 * <p>Uses a <b>strictly monotonic saturating aggregate</b> {@code ((S / (S + c)) + alpha * max) /
 * (1 + alpha)} over Kahan-compensated sums in canonical ID-sorted order (never mutating input
 * {@link ParasiticSummary} arrays). Adding any positive defect can never lower a term score, and
 * removing one can never raise it.
 *
 * <p><b>Scope note:</b> Single-net incremental local-delta scoring is intentionally deferred to
 * Tier 4 alongside concrete movement operators; Tier 3 exposes full-snapshot evaluation and
 * per-pair hot-spot comparison.
 */
public final class CompositeObjective {

  private static final double SATURATION_COUPLING = 64.0;
  private static final double SATURATION_RETURN_PATH = 32.0;
  private static final double SATURATION_VIA_STUB = 32.0;
  private static final double SATURATION_DISCONTINUITY = 8.0;

  private static final Comparator<CouplingScore> COUPLING_ORDER =
      Comparator.comparingInt(CouplingScore::layerA)
          .thenComparingInt(CouplingScore::layerB)
          .thenComparingInt(CouplingScore::netA)
          .thenComparingInt(CouplingScore::netB)
          .thenComparing(CouplingScore::broadside)
          .thenComparingDouble(CouplingScore::edgeGapUnits)
          .thenComparingDouble(CouplingScore::normalizedCoupling);

  private static final Comparator<ReturnPathRisk> RISK_ORDER =
      Comparator.comparingInt(ReturnPathRisk::layer)
          .thenComparingInt(ReturnPathRisk::itemId)
          .thenComparing(ReturnPathRisk::nearAntipadWall)
          .thenComparing(ReturnPathRisk::crossesSplitPlane)
          .thenComparing(ReturnPathRisk::missingStitchVia)
          .thenComparingDouble(ReturnPathRisk::severity);

  private static final Comparator<ViaParasiticModel> VIA_ORDER =
      Comparator.comparingInt(ViaParasiticModel::viaId);

  private static final Comparator<DiscontinuityReport> DISC_ORDER =
      Comparator.comparingInt(DiscontinuityReport::traceId)
          .thenComparingInt(DiscontinuityReport::acuteCornerCount)
          .thenComparing(DiscontinuityReport::isNeckDown)
          .thenComparing(DiscontinuityReport::isDanglingStub)
          .thenComparingDouble(DiscontinuityReport::severity);

  private CompositeObjective() {}

  /**
   * Evaluates {@code summary} and optional {@code lengthSnapshot} under {@code weights}/{@code
   * policy}.
   */
  public static CompositeScore evaluate(
      ParasiticSummary summary,
      LengthBudgetSnapshot lengthSnapshot,
      ObjectiveWeights weights,
      RulePolicy policy,
      Stoppable stoppable) {
    ObjectiveWeights w = weights != null ? weights : ObjectiveWeights.defaults();
    RulePolicy p = policy != null ? policy : RulePolicy.defaults();
    if (summary == null || w.totalWeight() <= 0.0) {
      return CompositeScore.unavailable(w, p);
    }

    int mask = 0;
    double weightedSum = 0.0;
    double activeWeightSum = 0.0;
    double alpha = w.hotSpotAlpha();

    // 1. Edge / broadside coupling term
    double couplingTerm = 0.0;
    double maxCoupling = 0.0;
    boolean truncated = false;
    TreeMap<Long, Double> pairMax = new TreeMap<>();
    if (w.coupling() > 0.0 && summary.couplings() != null) {
      mask |= CompositeScore.BIT_COUPLING;
      truncated = summary.couplings().length >= ParasiticModelEngine.MAX_COUPLING_RECORDS;
      CouplingScore[] copy = summary.couplings().clone();
      Arrays.sort(copy, Comparator.nullsLast(COUPLING_ORDER));
      double sum = 0.0;
      double comp = 0.0;
      for (int i = 0; i < copy.length; i++) {
        if ((i & 255) == 0) {
          checkCancelled(stoppable);
        }
        CouplingScore c = copy[i];
        if (c == null) {
          continue;
        }
        double v = clamp01(c.normalizedCoupling());
        double y = v - comp;
        double t = sum + y;
        comp = (t - sum) - y;
        sum = t;
        if (v > maxCoupling) {
          maxCoupling = v;
        }
        long key = pairKey(c.layerA(), c.layerB(), c.netA(), c.netB());
        pairMax.merge(key, v, Math::max);
      }
      couplingTerm = monotonicAggregate(sum, maxCoupling, SATURATION_COUPLING, alpha);
      weightedSum += w.coupling() * couplingTerm;
      activeWeightSum += w.coupling();
    }

    // 2. Return-path continuity risk term
    double riskTerm = 0.0;
    if (w.returnPath() > 0.0 && summary.returnPathRisks() != null) {
      mask |= CompositeScore.BIT_RETURN_PATH;
      ReturnPathRisk[] copy = summary.returnPathRisks().clone();
      Arrays.sort(copy, Comparator.nullsLast(RISK_ORDER));
      double sum = 0.0;
      double comp = 0.0;
      double maxV = 0.0;
      for (int i = 0; i < copy.length; i++) {
        if ((i & 255) == 0) {
          checkCancelled(stoppable);
        }
        ReturnPathRisk r = copy[i];
        if (r == null) {
          continue;
        }
        double v = clamp01(r.severity());
        double y = v - comp;
        double t = sum + y;
        comp = (t - sum) - y;
        sum = t;
        if (v > maxV) {
          maxV = v;
        }
      }
      riskTerm = monotonicAggregate(sum, maxV, SATURATION_RETURN_PATH, alpha);
      weightedSum += w.returnPath() * riskTerm;
      activeWeightSum += w.returnPath();
    }

    // 3. Via & stub parasitic term (normalized from [1.0, maxRelativeL] using board layerCount)
    double viaTerm = 0.0;
    if (w.viaStub() > 0.0 && summary.viaModels() != null) {
      mask |= CompositeScore.BIT_VIA_STUB;
      CopperDensityField df = summary.densityField();
      int layerCount = df != null ? Math.max(2, df.layerCount()) : 2;
      double maxRelL = (layerCount - 1) + 0.5 * Math.max(0, layerCount - 1);
      double denom = Math.max(1.0, maxRelL - 1.0);
      ViaParasiticModel[] copy = summary.viaModels().clone();
      Arrays.sort(copy, Comparator.nullsLast(VIA_ORDER));
      double sum = 0.0;
      double comp = 0.0;
      double maxV = 0.0;
      for (int i = 0; i < copy.length; i++) {
        if ((i & 255) == 0) {
          checkCancelled(stoppable);
        }
        ViaParasiticModel vm = copy[i];
        if (vm == null || !Double.isFinite(vm.relativeInductance())) {
          continue;
        }
        double v = clamp01((vm.relativeInductance() - 1.0) / denom);
        double y = v - comp;
        double t = sum + y;
        comp = (t - sum) - y;
        sum = t;
        if (v > maxV) {
          maxV = v;
        }
      }
      viaTerm = monotonicAggregate(sum, maxV, SATURATION_VIA_STUB, alpha);
      weightedSum += w.viaStub() * viaTerm;
      activeWeightSum += w.viaStub();
    }

    // 4. Trace discontinuity term
    double discTerm = 0.0;
    if (w.discontinuity() > 0.0 && summary.discontinuities() != null) {
      mask |= CompositeScore.BIT_DISCONTINUITY;
      DiscontinuityReport[] copy = summary.discontinuities().clone();
      Arrays.sort(copy, Comparator.nullsLast(DISC_ORDER));
      double sum = 0.0;
      double comp = 0.0;
      double maxV = 0.0;
      for (int i = 0; i < copy.length; i++) {
        if ((i & 255) == 0) {
          checkCancelled(stoppable);
        }
        DiscontinuityReport d = copy[i];
        if (d == null) {
          continue;
        }
        double v = clamp01(d.severity());
        double y = v - comp;
        double t = sum + y;
        comp = (t - sum) - y;
        sum = t;
        if (v > maxV) {
          maxV = v;
        }
      }
      discTerm = monotonicAggregate(sum, maxV, SATURATION_DISCONTINUITY, alpha);
      weightedSum += w.discontinuity() * discTerm;
      activeWeightSum += w.discontinuity();
    }

    // 5. Copper-density imbalance term
    double densityTerm = 0.0;
    CopperDensityField df = summary.densityField();
    if (w.density() > 0.0
        && df != null
        && df.layerCount() > 0
        && df.width() > 0
        && df.height() > 0) {
      mask |= CompositeScore.BIT_DENSITY;
      densityTerm = clamp01(df.imbalanceRatio());
      weightedSum += w.density() * densityTerm;
      activeWeightSum += w.density();
    }

    // 6. Wire-length overhead term (only set when LengthBudgetSnapshot is supplied)
    double lengthTerm = 0.0;
    if (w.length() > 0.0 && lengthSnapshot != null) {
      mask |= CompositeScore.BIT_LENGTH;
      double ratio = Math.max(0.0, lengthSnapshot.globalOverheadRatio());
      double cap = Math.max(1e-9, p.maxGlobalOverheadRatio());
      lengthTerm = clamp01(ratio / cap);
      weightedSum += w.length() * lengthTerm;
      activeWeightSum += w.length();
    }

    if (mask == 0 || activeWeightSum <= 0.0) {
      return CompositeScore.unavailable(w, p);
    }
    DataFidelity fidelity =
        summary.overallFidelity() != null
            ? summary.overallFidelity()
            : DataFidelity.RELATIVE_FALLBACK;
    double total = weightedSum / activeWeightSum;
    return new CompositeScore(
        total,
        fidelity,
        mask,
        truncated,
        couplingTerm,
        riskTerm,
        viaTerm,
        discTerm,
        densityTerm,
        lengthTerm,
        maxCoupling,
        pairMax,
        w,
        p);
  }

  /**
   * Compares {@code candidate} against {@code baseline}, failing closed when masks, fidelities,
   * weights, or policies differ, and checking per-pair coupling hot-spot regressions.
   */
  public static ComparisonResult compare(CompositeScore baseline, CompositeScore candidate) {
    if (baseline == null
        || candidate == null
        || !baseline.isAvailable()
        || !candidate.isAvailable()) {
      return new ComparisonResult(false, Double.NaN, false, false, false, "unavailable score");
    }
    boolean truncated = baseline.couplingsTruncated() || candidate.couplingsTruncated();
    if (!Objects.equals(baseline.weights(), candidate.weights())) {
      return new ComparisonResult(false, Double.NaN, false, false, truncated, "mismatched weights");
    }
    if (!Objects.equals(baseline.policy(), candidate.policy())) {
      return new ComparisonResult(false, Double.NaN, false, false, truncated, "mismatched policy");
    }
    if (baseline.activeTermMask() != candidate.activeTermMask()) {
      return new ComparisonResult(
          false, Double.NaN, false, false, truncated, "active term mismatch");
    }
    if (baseline.overallFidelity() != candidate.overallFidelity()) {
      return new ComparisonResult(false, Double.NaN, false, false, truncated, "fidelity mismatch");
    }

    RulePolicy policy = candidate.policy();
    boolean hotSpotRegressed = false;
    for (Map.Entry<Long, Double> entry : candidate.pairMaxCoupling().entrySet()) {
      double candV = entry.getValue();
      double baseV = baseline.pairMaxCoupling().getOrDefault(entry.getKey(), 0.0);
      double inc = candV - baseV;
      if (inc > policy.maxPairHotSpotIncrease() && inc > policy.hotSpotAbsFloor()) {
        hotSpotRegressed = true;
        break;
      }
    }

    double delta = candidate.totalScore() - baseline.totalScore();
    boolean improved = delta < -1e-9 && !hotSpotRegressed;
    String reason =
        hotSpotRegressed
            ? "per-pair hot-spot regressed"
            : (improved ? "improved" : (delta > 1e-9 ? "regressed" : "neutral"));
    return new ComparisonResult(true, delta, improved, hotSpotRegressed, truncated, reason);
  }

  private static double monotonicAggregate(
      double sum, double maxVal, double saturationC, double alpha) {
    if (sum <= 0.0 && maxVal <= 0.0) {
      return 0.0;
    }
    double satSum = sum / (sum + Math.max(1e-9, saturationC));
    return clamp01((satSum + alpha * clamp01(maxVal)) / (1.0 + alpha));
  }

  /**
   * Packs canonicalized {@code (layerA, layerB, netA, netB)} into a 64-bit key ({@code 8:8:16:16}
   * bits, supporting up to 255 layers and 65,535 non-negative nets). Tier 4's inner move loop
   * should use a dedicated local-delta evaluator rather than allocating a {@code TreeMap} per
   * probe.
   */
  private static long pairKey(int layerA, int layerB, int netA, int netB) {
    int lLo = Math.max(0, Math.min(layerA, layerB)) & 0xFF;
    int lHi = Math.max(0, Math.max(layerA, layerB)) & 0xFF;
    int nLo = Math.max(0, Math.min(netA, netB)) & 0xFFFF;
    int nHi = Math.max(0, Math.max(netA, netB)) & 0xFFFF;
    return ((long) lLo << 56) | ((long) lHi << 48) | ((long) nLo << 32) | nHi;
  }

  private static double clamp01(double value) {
    if (!Double.isFinite(value) || value <= 0.0) {
      return 0.0;
    }
    return Math.min(1.0, value);
  }

  private static void checkCancelled(Stoppable stoppable) {
    if (Thread.currentThread().isInterrupted()
        || (stoppable != null && stoppable.isStopRequested())) {
      throw new IllegalStateException("Composite objective evaluation cancelled");
    }
  }
}
