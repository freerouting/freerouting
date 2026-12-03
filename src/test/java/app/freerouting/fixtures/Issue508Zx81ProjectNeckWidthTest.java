package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.DsnFileSettings;
import app.freerouting.settings.sources.KiCadProjectSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * ZX81 board of discussion #508: net classes of 0.3 mm and 0.5 mm, and a {@code .kicad_pro} whose
 * minimum track width, 0.15 mm, is the neck width. The necked retry routed a connection whose
 * class-width search failed in the first pass, where a failure is congestion that the later passes
 * resolve, over its whole length at 0.15 mm, and {@code start_necked} then routed every later
 * connection of its net at 0.15 mm (48 segments, 403 mm, on the full run, most of them through the
 * optimizer). With {@code --router.neck_width_um=0}, the board routes completely at its class
 * widths. The neck now waits until the passes stop improving the board.
 */
class Issue508Zx81ProjectNeckWidthTest extends RoutingFixtureTest {

  @Test
  void aFailureInTheFirstPassIsNotNecked() throws IOException {
    RoutingJob job = getRoutingJob("Issue508-ZX81.dsn");
    job.kicadProject = KiCadProject.read(TestFixtures.resolvePath("Issue508-ZX81.kicad_pro"));
    job.routerSettings =
        new SettingsMerger(
                new DefaultSettings(),
                new DsnFileSettings(job.input.getData(), job.input.getFilename()),
                new KiCadProjectSettings(job.kicadProject),
                new CliSettings(
                    new String[] {
                      "-mp",
                      "1",
                      "--router.max_threads=1",
                      "--router.optimizer.enabled=false",
                      "--router.job_timeout=00:05:00"
                    }))
            .merge();
    assertEquals(150.0, job.routerSettings.getNeckWidthUm(), 1e-9);

    runRoutingJob(job);

    // the floor of the project still holds on the board
    int minHalfWidth = (int) Math.ceil(job.board.communication.physicalToBoard(150, Unit.UM) / 2);
    assertEquals(minHalfWidth, job.board.rules.getMinAllowedTraceHalfWidth());

    List<String> narrow = new ArrayList<>();
    for (Trace trace : job.board.getTraces()) {
      int netNo = trace.getNetNumber(0);
      int classHalfWidth = job.board.rules.getTraceHalfWidth(netNo, trace.getLayer());
      if (trace.getHalfWidth() < classHalfWidth) {
        narrow.add(
            job.board.rules.nets.get(netNo).name
                + " on layer "
                + trace.getLayer()
                + ": half width "
                + trace.getHalfWidth()
                + " < "
                + classHalfWidth);
      }
    }
    assertTrue(
        narrow.isEmpty(),
        () -> narrow.size() + " traces narrower than their net class width: " + narrow);
  }
}
