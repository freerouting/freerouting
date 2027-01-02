package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfNeuralPlacementTest extends RoutingFixtureTest {

  @Test
  void theKiCadBoardStillRoutesWhenPlacementIsOff() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-place-chain.dsn", settings);
    job.routerSettings.maxThreads = 1;
    assertTrue(
        job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-place-chain.kicad_pcb").toString()));
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    assertEquals(
        0,
        new BoardStatistics(job.board).connections.incompleteCount,
        "traces=" + job.board.getTraces().size());
  }

  @Test
  void shortestChainScorerMovesTheUnlockedComponentAndKeepsTheLockedOne() throws Exception {
    RoutingJob job = place("shortest_chain");
    Component locked = job.board.components.get("J2");
    Component unlocked = job.board.components.get("C1");
    Component connector = job.board.components.get("J1");
    assertEquals(
        0,
        new BoardStatistics(job.board).connections.incompleteCount,
        "C1 at "
            + mm(job, unlocked.getExactLocation().x)
            + ","
            + mm(job, unlocked.getExactLocation().y)
            + " traces="
            + job.board.getTraces().size());
    assertTrue(
        new DesignRulesChecker(job.board, job.drcSettings).getAllClearanceViolations().isEmpty());
    assertEquals(26.0, mm(job, locked.getExactLocation().x), 1.0e-6);
    assertEquals(-10.0, mm(job, locked.getExactLocation().y), 1.0e-6);
    assertEquals(0.0, locked.getRotationInDegree(), 1.0e-9);
    assertEquals(4.0, mm(job, connector.getExactLocation().x), 1.0e-6);
    assertEquals(-10.0, mm(job, connector.getExactLocation().y), 1.0e-6);
    assertNotEquals(-16.0, mm(job, unlocked.getExactLocation().y), 1.0e-6);

    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(job.board, ses, "rf-place-chain.dsn");
    String text = ses.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("(place C1"), "SES does not contain the C1 place");
    assertTrue(
        !text.contains("(place C1 150000 -160000"), "SES still has the original C1 position");
    assertTrue(text.contains("(place J1 40000 -100000 front 0)"));
    assertTrue(text.contains("(place J2 260000 -100000 front 0)"));
  }

  @Test
  void unknownLocksMoveNothingUnlessTheUserAllowsIt() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob unknown = getRoutingJob("rf-place-chain.dsn", settings);
    unknown.routerSettings.maxThreads = 1;
    unknown.routerSettings.rf.surrogateModel = "shortest_chain";
    unknown.routerSettings.rf.neuralPlacement = true;
    unknown.routerSettings.rf.neuralRouting = false;
    runRoutingJob(unknown);
    assertEquals(RoutingJobState.COMPLETED, unknown.state);
    assertEquals(
        -16.0, mm(unknown, unknown.board.components.get("C1").getExactLocation().y), 1.0e-6);

    RoutingJob allowed = getRoutingJob("rf-place-chain.dsn", settings);
    allowed.routerSettings.maxThreads = 1;
    allowed.routerSettings.rf.surrogateModel = "shortest_chain";
    allowed.routerSettings.rf.neuralPlacement = true;
    allowed.routerSettings.rf.neuralRouting = false;
    allowed.routerSettings.rf.placementAllow = new String[] {"C1"};
    runRoutingJob(allowed);
    assertEquals(RoutingJobState.COMPLETED, allowed.state);
    assertNotEquals(
        -16.0, mm(allowed, allowed.board.components.get("C1").getExactLocation().y), 1.0e-6);
    assertEquals(
        -10.0, mm(allowed, allowed.board.components.get("J2").getExactLocation().y), 1.0e-6);
  }

  @Test
  void neuralOffLeavesTheOriginalPlacementInTheSes() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-place-chain.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.surrogateModel = "shortest_chain";
    job.routerSettings.rf.neuralPlacement = false;
    job.routerSettings.rf.neuralRouting = false;
    assertTrue(
        job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-place-chain.kicad_pcb").toString()));
    runRoutingJob(job);
    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(job.board, ses, "rf-place-chain.dsn");
    String text = ses.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("(place C1 150000 -160000"), "SES lost the original C1 position");
    assertTrue(text.contains("(place J1 40000 -100000 front 0)"));
    assertTrue(text.contains("(place J2 260000 -100000 front 0)"));
  }

  @Test
  void finishedPlacementIsScoredAgainstTheOriginalRoutedLayout() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob original = getRoutingJob("rf-place-chain.dsn", settings);
    original.routerSettings.maxThreads = 1;
    original.routerSettings.rf.surrogateModel = "shortest_chain";
    original.routerSettings.rf.neuralPlacement = false;
    original.routerSettings.rf.neuralRouting = false;
    assertTrue(
        original.loadKiCadBoardZones(
            TestFixtures.resolvePath("rf-place-chain.kicad_pcb").toString()));
    runRoutingJob(original);
    Map<String, Map<String, Double>> expected = original.rfReportOriginalChainInputs();

    RoutingJob placed = place("shortest_chain");
    assertNotEquals(
        -16.0, mm(placed, placed.board.components.get("C1").getExactLocation().y), 1.0e-6);
    assertEquals(expected, placed.rfReportOriginalChainInputs());
  }

  private RoutingJob place(String model) throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-place-chain.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.surrogateModel = model;
    job.routerSettings.rf.neuralPlacement = true;
    job.routerSettings.rf.neuralRouting = false;
    job.routerSettings.rf.neuralCandidates = 8;
    assertTrue(
        job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-place-chain.kicad_pcb").toString()));
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    return job;
  }

  private static double mm(RoutingJob job, double boardUnits) {
    return app.freerouting.rules.PhysicalLengthUnits.boardToMm(boardUnits, job.board.communication);
  }
}
