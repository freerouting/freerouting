package app.freerouting.board.signalintegrity.models;

/** Immutable quasi-static cross-section impedance and coupling lookup result. */
public record CrossSectionResult(double z0Ohms, double couplingCoeff, DataFidelity fidelity) {}
