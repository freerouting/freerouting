package app.freerouting.board.signalintegrity.models;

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
}
