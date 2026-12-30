package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.rules.RfSurrogateScorer;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfNeuralSesScoreTest extends RoutingFixtureTest {

  @Test
  void scoringUsesTheSameSesResolutionAsTheWrittenSession() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(2);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-place-chain.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.surrogateModel = "shortest_chain";
    assertEquals(
        true,
        job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-place-chain.kicad_pcb").toString()));
    runRoutingJob(job);

    List<RfSurrogateScorer.ScorableChain> chains = RfSurrogateScorer.scorableChains(job.board);
    assertFalse(chains.isEmpty());
    RfSurrogateScorer.ScorableChain chain = chains.get(0);
    Map<String, Double> live = RfSurrogateScorer.measuredInputs(job.board, chain);
    assertNotNull(live);

    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(job.board, ses, "rf-place-chain.dsn");

    RoutingBoard restored = job.board.deepCopy();
    List<Item> copper = new ArrayList<>();
    copper.addAll(restored.getTraces());
    copper.addAll(restored.getVias());
    for (Item item : copper) {
      if (item.isDeletionForbidden()) {
        item.setFixedState(FixedState.UNFIXED);
      }
      restored.removeItem(item);
    }
    SesReader.read(new ByteArrayInputStream(ses.toByteArray()), restored);
    Map<String, Double> readBack = RfSurrogateScorer.measuredInputs(restored, chain);
    assertNotNull(readBack);
    for (String key : live.keySet()) {
      Double left = live.get(key);
      Double right = readBack.get(key);
      if (left == null || right == null) {
        assertEquals(left, right, key);
      } else {
        assertEquals(left, right, 1.0e-9, key);
      }
    }
    assertEquals(
        app.freerouting.rules.RfNeuralAcceptance.shortestScore(live),
        app.freerouting.rules.RfNeuralAcceptance.shortestScore(readBack),
        1.0e-12);
  }
}
