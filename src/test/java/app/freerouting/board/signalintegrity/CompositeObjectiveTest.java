package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CopperDensityField;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CouplingScore;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DiscontinuityReport;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ReturnPathRisk;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.ViaParasiticModel;
import app.freerouting.board.signalintegrity.scoring.ComparisonResult;
import app.freerouting.board.signalintegrity.scoring.CompositeObjective;
import app.freerouting.board.signalintegrity.scoring.CompositeScore;
import app.freerouting.board.signalintegrity.scoring.LengthBudgetSnapshot;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaKind;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link CompositeObjective}, {@link ObjectiveWeights}, and {@link RulePolicy}. */
class CompositeObjectiveTest {

  private static CopperDensityField dummyDensity(int layers, double imbalance) {
    return new CopperDensityField(layers, 4, 4, new float[layers * 16], 0.1, 0.2, imbalance);
  }

  private static ParasiticSummary summaryWith(
      DataFidelity fidelity,
      CouplingScore[] couplings,
      ReturnPathRisk[] risks,
      ViaParasiticModel[] vias,
      DiscontinuityReport[] discs,
      CopperDensityField df) {
    return new ParasiticSummary(1L, 0L, fidelity, couplings, risks, vias, discs, df);
  }

  @Test
  void enforcesWeightValidationNullGuardsAndZeroWeightUnavailability() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new ObjectiveWeights(-0.1, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ObjectiveWeights(Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ObjectiveWeights(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, Double.POSITIVE_INFINITY));

    ObjectiveWeights zero = new ObjectiveWeights(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    CompositeScore zeroScore =
        CompositeObjective.evaluate(
            summaryWith(
                DataFidelity.CALIBRATED,
                new CouplingScore[0],
                new ReturnPathRisk[0],
                new ViaParasiticModel[0],
                new DiscontinuityReport[0],
                dummyDensity(4, 0.2)),
            null,
            zero,
            RulePolicy.defaults(),
            null);
    assertFalse(zeroScore.isAvailable());

    CompositeScore nullScore = CompositeObjective.evaluate(null, null, null, null, null);
    assertFalse(nullScore.isAvailable());
    assertFalse(CompositeObjective.compare(nullScore, zeroScore).comparable());
  }

  @Test
  void monotonicityAndZeroToOneDefectComparabilityHold() {
    ObjectiveWeights w = ObjectiveWeights.defaults();
    RulePolicy p = RulePolicy.defaults();
    CopperDensityField df = dummyDensity(4, 0.1);

    // Adding a mediocre defect MUST never lower the score (no count-dilution bug!)
    ParasiticSummary oneDisc =
        summaryWith(
            DataFidelity.RELATIVE_FALLBACK,
            new CouplingScore[] {
              new CouplingScore(1, 2, 0, 0, false, 0.8, 100.0, DataFidelity.RELATIVE_FALLBACK)
            },
            new ReturnPathRisk[0],
            new ViaParasiticModel[0],
            new DiscontinuityReport[0],
            df);
    ParasiticSummary twoDisc =
        summaryWith(
            DataFidelity.RELATIVE_FALLBACK,
            new CouplingScore[] {
              new CouplingScore(1, 2, 0, 0, false, 0.8, 100.0, DataFidelity.RELATIVE_FALLBACK),
              new CouplingScore(3, 4, 0, 0, false, 0.2, 300.0, DataFidelity.RELATIVE_FALLBACK)
            },
            new ReturnPathRisk[0],
            new ViaParasiticModel[0],
            new DiscontinuityReport[] {new DiscontinuityReport(10, 1, false, false, 0.25)},
            df);

    CompositeScore s1 = CompositeObjective.evaluate(oneDisc, null, w, p, null);
    CompositeScore s2 = CompositeObjective.evaluate(twoDisc, null, w, p, null);
    // 0 -> 1 discontinuity stays comparable!
    ComparisonResult cmp = CompositeObjective.compare(s1, s2);
    assertTrue(cmp.comparable());
    assertTrue(s2.couplingTerm() > s1.couplingTerm(), "Adding coupling defect must raise term");
    assertTrue(
        s2.discontinuityTerm() > s1.discontinuityTerm(),
        "0 -> 1 discontinuity must raise term and stay comparable");
    assertTrue(s2.totalScore() > s1.totalScore());
    assertFalse(cmp.improved());
    assertEquals(0, s1.activeTermMask() & CompositeScore.BIT_LENGTH); // null snapshot unset bit
  }

  @Test
  void detectsSecondaryPairHotSpotRegressionAndFailsClosedOnMismatches() {
    ObjectiveWeights w = ObjectiveWeights.defaults();
    RulePolicy p = new RulePolicy(0.05, 0.15, 0.5, 0.05, 0.02, true, false);
    CopperDensityField df = dummyDensity(4, 0.1);

    // Base has high pair (1,2)=0.8 and low secondary pair (3,4)=0.10
    ParasiticSummary baseSum =
        summaryWith(
            DataFidelity.RELATIVE_FALLBACK,
            new CouplingScore[] {
              new CouplingScore(1, 2, 0, 0, false, 0.80, 100.0, DataFidelity.RELATIVE_FALLBACK),
              new CouplingScore(3, 4, 0, 0, false, 0.10, 500.0, DataFidelity.RELATIVE_FALLBACK)
            },
            new ReturnPathRisk[0],
            new ViaParasiticModel[0],
            new DiscontinuityReport[0],
            df);
    // Candidate lowers (1,2) strongly (global peak drops!) but bumps secondary pair (3,4) by +0.12
    ParasiticSummary candSum =
        summaryWith(
            DataFidelity.RELATIVE_FALLBACK,
            new CouplingScore[] {
              new CouplingScore(1, 2, 0, 0, false, 0.40, 200.0, DataFidelity.RELATIVE_FALLBACK),
              new CouplingScore(3, 4, 0, 0, false, 0.22, 350.0, DataFidelity.RELATIVE_FALLBACK)
            },
            new ReturnPathRisk[0],
            new ViaParasiticModel[0],
            new DiscontinuityReport[0],
            df);

    CompositeScore baseScore = CompositeObjective.evaluate(baseSum, null, w, p, null);
    CompositeScore candScore = CompositeObjective.evaluate(candSum, null, w, p, null);
    ComparisonResult hotSpotCmp = CompositeObjective.compare(baseScore, candScore);
    assertTrue(hotSpotCmp.comparable());
    assertTrue(hotSpotCmp.hotSpotRegressed(), "Must catch secondary-pair regression");
    assertFalse(hotSpotCmp.improved());

    // Cross-fidelity mismatch fails closed
    CompositeScore calScore =
        CompositeObjective.evaluate(
            summaryWith(
                DataFidelity.CALIBRATED,
                new CouplingScore[0],
                new ReturnPathRisk[0],
                new ViaParasiticModel[0],
                new DiscontinuityReport[0],
                df),
            null,
            w,
            p,
            null);
    assertFalse(CompositeObjective.compare(baseScore, calScore).comparable());

    // Weight mismatch fails closed
    CompositeScore otherW =
        CompositeObjective.evaluate(baseSum, null, ObjectiveWeights.couplingOnly(), p, null);
    assertFalse(CompositeObjective.compare(baseScore, otherW).comparable());

    // Truncation flag propagated when >= MAX_COUPLING_RECORDS
    CouplingScore[] full = new CouplingScore[ParasiticModelEngine.MAX_COUPLING_RECORDS];
    for (int i = 0; i < full.length; i++) {
      full[i] =
          new CouplingScore(i, i + 1, 0, 0, false, 0.1, 100.0, DataFidelity.RELATIVE_FALLBACK);
    }
    CompositeScore trunc =
        CompositeObjective.evaluate(
            summaryWith(
                DataFidelity.RELATIVE_FALLBACK,
                full,
                new ReturnPathRisk[0],
                new ViaParasiticModel[0],
                new DiscontinuityReport[0],
                df),
            null,
            w,
            p,
            null);
    assertTrue(trunc.couplingsTruncated());
  }

  @Test
  void rulePolicyHardGatesPerNetFloorDeterminismAndInterruptWork() {
    RulePolicy p = RulePolicy.defaults();
    assertTrue(p.hardGatesPass(5, 5, 0, 0));
    assertFalse(p.hardGatesPass(5, 6, 0, 0));
    assertFalse(p.hardGatesPass(5, 5, 0, 1));
    assertTrue(p.isGroupLocked(GroupKind.CONFIRMED_HINT));
    assertFalse(p.isGroupLocked(GroupKind.GEOMETRY_PAIR_CANDIDATE));

    // Short trace (100 units = 0.1 mm) adding 50 units (0.05 mm, +50%) allowed by 0.5 mm floor
    LengthBudgetSnapshot shortOk =
        new LengthBudgetSnapshot(1000.0, 1040.0, 1000.0, new long[] {100}, new long[] {150});
    assertTrue(p.isLengthBudgetSatisfied(shortOk));

    // Long trace (10,000 units = 10 mm) adding 2,000 units (+20% > 15% cap) rejected
    LengthBudgetSnapshot perNetFail =
        new LengthBudgetSnapshot(
            100_000.0, 102_000.0, 1000.0, new long[] {10_000}, new long[] {12_000});
    assertFalse(p.isLengthBudgetSatisfied(perNetFail));

    // Global ratio > 5% rejected
    LengthBudgetSnapshot globalFail =
        new LengthBudgetSnapshot(10_000.0, 10_600.0, 1000.0, null, null);
    assertFalse(p.isLengthBudgetSatisfied(globalFail));

    // Reversed input order yields bit-for-bit identical score & never mutates input array
    CouplingScore a =
        new CouplingScore(1, 2, 0, 0, false, 0.3, 100.0, DataFidelity.RELATIVE_FALLBACK);
    CouplingScore b =
        new CouplingScore(3, 4, 0, 0, false, 0.7, 50.0, DataFidelity.RELATIVE_FALLBACK);
    CouplingScore[] arr1 = {a, b};
    CouplingScore[] arr2 = {b, a};
    ObjectiveWeights w = ObjectiveWeights.defaults();
    CompositeScore s1 =
        CompositeObjective.evaluate(
            summaryWith(
                DataFidelity.RELATIVE_FALLBACK,
                arr1,
                new ReturnPathRisk[0],
                new ViaParasiticModel[] {
                  new ViaParasiticModel(
                      1, ViaKind.THROUGH_HOLE, 2.5, null, null, 0, DataFidelity.RELATIVE_FALLBACK)
                },
                new DiscontinuityReport[0],
                dummyDensity(4, 0.2)),
            null,
            w,
            p,
            null);
    CompositeScore s2 =
        CompositeObjective.evaluate(
            summaryWith(
                DataFidelity.RELATIVE_FALLBACK,
                arr2,
                new ReturnPathRisk[0],
                new ViaParasiticModel[] {
                  new ViaParasiticModel(
                      1, ViaKind.THROUGH_HOLE, 2.5, null, null, 0, DataFidelity.RELATIVE_FALLBACK)
                },
                new DiscontinuityReport[0],
                dummyDensity(4, 0.2)),
            null,
            w,
            p,
            null);
    assertEquals(
        Double.doubleToRawLongBits(s1.totalScore()), Double.doubleToRawLongBits(s2.totalScore()));
    assertEquals(b, arr2[0], "Input ParasiticSummary arrays must never be mutated");

    // Clean abort on thread interrupt
    Thread.currentThread().interrupt();
    try {
      assertThrows(
          IllegalStateException.class,
          () ->
              CompositeObjective.evaluate(
                  summaryWith(
                      DataFidelity.RELATIVE_FALLBACK,
                      arr1,
                      new ReturnPathRisk[0],
                      new ViaParasiticModel[0],
                      new DiscontinuityReport[0],
                      dummyDensity(2, 0.0)),
                  null,
                  w,
                  p,
                  null));
    } finally {
      Thread.interrupted();
    }
  }
}
