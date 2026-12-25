package app.freerouting.board.signalintegrity.models;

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
