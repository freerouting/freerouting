package app.freerouting.board.signalintegrity.models;

import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaKind;

/**
 * Deeply immutable Tier 2 field and parasitic model snapshot derived from a {@code
 * StructuralContext} and optional {@code LayerStackup}.
 */
public record ParasiticSummary(
    long boardRevisionAtBuild,
    long buildNanos,
    DataFidelity overallFidelity,
    CouplingScore[] couplings,
    ReturnPathRisk[] returnPathRisks,
    ViaParasiticModel[] viaModels,
    DiscontinuityReport[] discontinuities,
    CopperDensityField densityField) {

  /** Explicit data fidelity state distinguishing calibrated physical units from fallbacks. */
  public enum DataFidelity {
    /** Computed from explicit finite physical stackup and/or Z metadata. */
    CALIBRATED,
    /** Dimensionless or geometry-normalized relative indicator (missing dielectric/Z data). */
    RELATIVE_FALLBACK,
    /** Required input was null, missing, or invalid; no physical value fabricated. */
    UNAVAILABLE
  }

  /** Immutable quasi-static cross-section impedance and coupling lookup result. */
  public record CrossSectionResult(double z0Ohms, double couplingCoeff, DataFidelity fidelity) {}

  /** Immutable edge or broadside coupling score between two nets across specified layers. */
  public record CouplingScore(
      int netA,
      int netB,
      int layerA,
      int layerB,
      boolean broadside,
      double normalizedCoupling,
      double edgeGapUnits,
      DataFidelity fidelity) {}

  /** Immutable return-path continuity risk indicator for a via transition or trace near a void. */
  public record ReturnPathRisk(
      int itemId,
      int layer,
      boolean crossesSplitPlane,
      boolean nearAntipadWall,
      boolean missingStitchVia,
      double severity,
      DataFidelity fidelity) {}

  /**
   * Immutable via and stub parasitic model.
   *
   * <p>{@code estimatedInductanceNh} and {@code stubResonanceGhz} are {@code null} whenever
   * required physical stackup or Z metadata is absent.
   */
  public record ViaParasiticModel(
      int viaId,
      ViaKind kind,
      double relativeInductance,
      Double estimatedInductanceNh,
      Double stubResonanceGhz,
      int sharedSpanForeignCount,
      DataFidelity fidelity) {}

  /** Immutable trace discontinuity score combining acute bends, width neck-downs, and stubs. */
  public record DiscontinuityReport(
      int traceId,
      int acuteCornerCount,
      boolean isNeckDown,
      boolean isDanglingStub,
      double severity) {}

  /**
   * Dedicated, bounded per-layer copper area-fraction density field (independent of {@code
   * BoardFieldContext}, which stores blurred repulsion charge rather than copper density).
   */
  public record CopperDensityField(
      int layerCount,
      int width,
      int height,
      float[] densityByLayerCell,
      double minDensity,
      double maxDensity,
      double imbalanceRatio) {

    /** Hard per-axis cell cap keeping memory bounded ({@code <= 16 KB} per layer). */
    public static final int MAX_CELLS_PER_AXIS = 64;

    /** Bounds-checked density lookup returning {@code 0.0f} if indices are out of range. */
    public float densityAt(int layer, int x, int y) {
      if (densityByLayerCell == null
          || layer < 0
          || layer >= layerCount
          || x < 0
          || x >= width
          || y < 0
          || y >= height) {
        return 0.0f;
      }
      int idx = (layer * width * height) + (y * width) + x;
      return idx < densityByLayerCell.length ? densityByLayerCell[idx] : 0.0f;
    }
  }

  /** Returns an empty {@link DataFidelity#UNAVAILABLE} summary when required inputs are absent. */
  public static ParasiticSummary unavailable() {
    return new ParasiticSummary(
        -1L,
        0L,
        DataFidelity.UNAVAILABLE,
        new CouplingScore[0],
        new ReturnPathRisk[0],
        new ViaParasiticModel[0],
        new DiscontinuityReport[0],
        new CopperDensityField(0, 0, 0, new float[0], 0.0, 0.0, 0.0));
  }

  /** Returns {@code true} when this summary matches {@code currentRevision}. */
  public boolean isCurrentForRevision(long currentRevision) {
    return this.boardRevisionAtBuild == currentRevision;
  }
}
