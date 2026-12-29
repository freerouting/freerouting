package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class BoardPhysicalStackupTest {

  @Test
  void stackedSublayersUseSeriesCapacitanceEquivalent() {
    BoardPhysicalStackup stackup =
        new BoardPhysicalStackup(
            List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    List.of(
                        new BoardPhysicalStackup.DielectricSublayer(
                            100.0, "Rogers4350B", 3.66, 0.0037),
                        new BoardPhysicalStackup.DielectricSublayer(200.0, "FR4", 4.5, 0.02)))));

    BoardPhysicalStackup.LayerProfile profile = stackup.profileForLayer("F.Cu");
    assertEquals(BoardPhysicalStackup.LineKind.MICROSTRIP, profile.kind());
    assertEquals(300.0, profile.profile().dielectricHeightUm(), 1e-9);
    assertEquals(4.18020304568528, profile.profile().er(), 1e-9);
    assertEquals(35.0, profile.profile().copperThicknessUm(), 1e-9);
  }

  @Test
  void twoLayerRogersUsesRealHeightAndPermittivity() {
    BoardPhysicalStackup stackup =
        new BoardPhysicalStackup(
            List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    List.of(
                        new BoardPhysicalStackup.DielectricSublayer(
                            508.0, "Rogers4350B", 3.66, 0.0037)))));

    StackupProfile profile = stackup.profileForLayer("F.Cu").profile();
    assertEquals(508.0, profile.dielectricHeightUm(), 1e-9);
    assertEquals(3.66, profile.er(), 1e-9);
    assertEquals(35.0, profile.copperThicknessUm(), 1e-9);
    ImpedanceSolver.SolvedGeometry solved = ImpedanceSolver.solveSingleEnded(50.0, profile, 25.0);
    assertTrue(solved.targetReachable());
    assertEquals(1050.0, solved.traceWidthUm(), 50.0);
  }

  @Test
  void singleCopperLayerUsesTheDielectricBelowIt() {
    BoardPhysicalStackup stackup =
        new BoardPhysicalStackup(
            List.of(new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0)),
            List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    List.of(
                        new BoardPhysicalStackup.DielectricSublayer(100.0, "dielectric", 4.0, 0.02),
                        new BoardPhysicalStackup.DielectricSublayer(
                            1500.0, "Aluminum", null, null)))));

    BoardPhysicalStackup.LayerProfile profile = stackup.profileForLayer("F.Cu");
    assertEquals(BoardPhysicalStackup.LineKind.MICROSTRIP, profile.kind());
    assertEquals(100.0, profile.profile().dielectricHeightUm(), 1e-9);
    assertEquals(4.0, profile.profile().er(), 1e-9);
  }

  @Test
  void innerLayerIsReportedAsUnsupportedStripline() {
    BoardPhysicalStackup stackup =
        new BoardPhysicalStackup(
            List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("In1.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "prepreg",
                    List.of(new BoardPhysicalStackup.DielectricSublayer(200.0, "FR4", 4.4, 0.02))),
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 2",
                    "core",
                    List.of(
                        new BoardPhysicalStackup.DielectricSublayer(1000.0, "FR4", 4.4, 0.02)))));

    BoardPhysicalStackup.LayerProfile inner = stackup.profileForLayer("In1.Cu");
    assertEquals(BoardPhysicalStackup.LineKind.STRIPLINE, inner.kind());
    assertNull(inner.profile());
    assertTrue(inner.detail().contains("stripline"));
    assertEquals(BoardPhysicalStackup.LineKind.MICROSTRIP, stackup.profileForLayer("F.Cu").kind());
    assertEquals(200.0, stackup.profileForLayer("F.Cu").profile().dielectricHeightUm(), 1e-9);
    assertEquals(1000.0, stackup.profileForLayer("B.Cu").profile().dielectricHeightUm(), 1e-9);
  }

  @Test
  void missingDielectricFallsBackWithoutThrowing() {
    BoardPhysicalStackup stackup =
        new BoardPhysicalStackup(
            List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            List.of());
    BoardPhysicalStackup.LayerProfile profile = stackup.profileForLayer("F.Cu");
    assertEquals(BoardPhysicalStackup.LineKind.UNSUPPORTED, profile.kind());
    assertNull(profile.profile());
    assertNotNull(profile.detail());
  }
}
