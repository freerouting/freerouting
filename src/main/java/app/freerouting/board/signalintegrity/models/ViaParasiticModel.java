package app.freerouting.board.signalintegrity.models;

import app.freerouting.board.signalintegrity.structure.ViaKind;

/**
 * Immutable via and stub parasitic model.
 *
 * <p>{@code estimatedInductanceNh} and {@code stubResonanceGhz} are {@code null} whenever required
 * physical stackup or Z metadata is absent.
 */
public record ViaParasiticModel(
    int viaId,
    ViaKind kind,
    double relativeInductance,
    Double estimatedInductanceNh,
    Double stubResonanceGhz,
    int sharedSpanForeignCount,
    DataFidelity fidelity) {}
