package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.kicad.KiCadBoardZones;
import app.freerouting.settings.sources.TestingSettings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A trace of the net that ends next to a round pad, inside the box of the pad but off its copper,
 * does not touch the pad.
 *
 * <p>{@code Plane-trace-end-in-pad-box-2layer.dsn}: a GND plane on F.Cu with the round GND pins J1
 * (left) and J2 (right), 1.7 mm in diameter, with thermal reliefs whose spokes are at 0 and 90
 * degrees. Four fixed vias of another net stand in front of the four sides of J1, so that the
 * refill drops its four spokes. A GND trace on F.Cu leaves the plane at 45 degrees towards J1 and
 * ends at (0.75 mm, 0.75 mm) from its centre: in the corner of the box of the pad, 1.06 mm from its
 * centre, in its thermal gap. The KiCad 10.0.8 DRC of this board reports J1 as not connected to the
 * trace; with the trace ending at (0.5 mm, 0.5 mm), on the copper of the pad, it reports no
 * unconnected item.
 */
class KiCadPlaneTraceEndInPadBoxTest extends RoutingFixtureTest {

  private static final String BOARD = "Plane-trace-end-in-pad-box-2layer.dsn";

  /** Loads the board and counts, without routing anything. */
  private RoutingJob load(Path dsn) throws IOException {
    TestingSettings settings = new TestingSettings();
    settings.setFanoutEnabled(false);
    settings.setRouterEnabled(false);
    settings.setOptimizerEnabled(false);
    RoutingJob job = getRoutingJob(BOARD, settings);
    if (dsn != null) {
      job.setInput(dsn.toFile());
    }
    job.kicadBoardZones =
        KiCadBoardZones.parse(
            Files.readString(
                TestFixtures.resolvePath("Plane-trace-end-in-pad-box-2layer.kicad_pcb"),
                StandardCharsets.UTF_8),
            "test.kicad_pcb");
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    return job;
  }

  private static int incompletes(RoutingJob job) {
    return new BoardStatistics(job.board).connections.incompleteCount;
  }

  /** The end of the trace is in the box of J1 but off its copper: J1 stays cut off the plane. */
  @Test
  void aTraceEndInTheBoxOfARoundPadDoesNotTouchIt() throws IOException {
    assertEquals(1, incompletes(load(null)), "J1 is not connected to the plane");
  }

  /** The same trace ending on the copper of J1 connects it to the plane. */
  @Test
  void aTraceEndOnTheCopperOfThePadTouchesIt(@TempDir Path tempDir) throws IOException {
    String text = Files.readString(TestFixtures.resolvePath(BOARD), StandardCharsets.UTF_8);
    String end = "11500 -9000  8750 -11750";
    assertTrue(text.contains(end), "the fixture has no trace ending at (8.75, -11.75)");
    Path dsn = tempDir.resolve(BOARD);
    Files.writeString(dsn, text.replace(end, "11500 -9000  8500 -12000"));

    assertEquals(0, incompletes(load(dsn)));
  }
}
