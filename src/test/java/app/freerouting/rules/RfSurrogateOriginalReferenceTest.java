package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RfSurrogateModelLoader;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.settings.sources.TestingSettings;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tiny made-up measured forest. No trained weights are stored in the repository. */
class RfSurrogateOriginalReferenceTest extends RoutingFixtureTest {

  @Test
  void scoringAgainstAStoredOriginalIsNotTheSameAsScoringAgainstItself(@TempDir Path tempDir)
      throws Exception {
    Path modelFile = tempDir.resolve("tiny-measured.json");
    Files.writeString(modelFile, signedTinyMeasuredJson(), StandardCharsets.UTF_8);
    RfSurrogateModel model = RfSurrogateModelLoader.load(modelFile);
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(2);
    var job = getRoutingJob("rf-place-chain.dsn", settings);
    job.routerSettings.maxThreads = 1;
    runRoutingJob(job);
    RoutingBoard board = job.board;
    Map<String, Map<String, Double>> originals = RfSurrogateScorer.captureOriginals(board, model);
    assertFalse(
        originals.isEmpty(),
        "chains="
            + RfSurrogateScorer.scorableChains(board, model)
            + " incomplete="
            + new app.freerouting.core.scoring.BoardStatistics(board).connections.incompleteCount);
    List<RfSurrogateScorer.ChainScore> againstSelf =
        RfSurrogateScorer.scoreBoard(board, model, Map.of(), null);
    List<RfSurrogateScorer.ChainScore> againstOriginal =
        RfSurrogateScorer.scoreBoard(board, model, Map.of(), originals);
    assertEquals(againstSelf.get(0).score(), againstOriginal.get(0).score());

    Map<String, Map<String, Double>> shifted = new LinkedHashMap<>();
    for (Map.Entry<String, Map<String, Double>> entry : originals.entrySet()) {
      Map<String, Double> copy = new LinkedHashMap<>(entry.getValue());
      copy.put("path_length_mm", copy.get("path_length_mm") + 1.0);
      shifted.put(entry.getKey(), copy);
    }
    List<RfSurrogateScorer.ChainScore> againstShifted =
        RfSurrogateScorer.scoreBoard(board, model, Map.of(), shifted);
    assertNotNull(againstSelf.get(0).score());
    assertNotEquals(againstSelf.get(0).score(), againstShifted.get(0).score());
    assertTrue(job.rfOriginalChainInputs == null || !job.rfOriginalChainInputs.isEmpty());
  }

  private static String signedTinyMeasuredJson() {
    String unsigned = tinyMeasuredJson("0".repeat(64));
    try {
      String checksum =
          HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(unsigned.getBytes(StandardCharsets.UTF_8)));
      return tinyMeasuredJson(checksum);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String tinyMeasuredJson(String checksum) {
    StringBuilder names = new StringBuilder();
    StringBuilder medians = new StringBuilder();
    StringBuilder ranges = new StringBuilder();
    for (int i = 0; i < RfMeasuredFeatures.FEATURE_NAMES.length; i++) {
      if (i > 0) {
        names.append(',');
        medians.append(',');
        ranges.append(',');
      }
      names.append('"').append(RfMeasuredFeatures.FEATURE_NAMES[i]).append('"');
      medians.append("0.0");
      ranges
          .append("{\"name\":\"")
          .append(RfMeasuredFeatures.FEATURE_NAMES[i])
          .append("\",\"min\":-1000,\"max\":1000,\"missing_rows\":0}");
    }
    String tree =
        "{\"nodes\":["
            + "{\"feature\":38,\"threshold\":-0.5,\"left\":1,\"right\":2,\"default_left\":true,"
            + "\"missing_type\":\"None\",\"decision\":\"<=\"},"
            + "{\"leaf\":0.9},"
            + "{\"leaf\":0.1}]}";
    String constant =
        "{\"nodes\":["
            + "{\"feature\":0,\"threshold\":0.0,\"left\":1,\"right\":2,\"default_left\":true,"
            + "\"missing_type\":\"None\",\"decision\":\"<=\"},"
            + "{\"leaf\":0.2},"
            + "{\"leaf\":0.2}]}";
    StringBuilder models = new StringBuilder();
    String[] targets = {
      "dS11_145",
      "dS21_145",
      "dS11_435",
      "dS21_435",
      "dS11_870",
      "dS21_870",
      "dS11_1296",
      "dS21_1296"
    };
    for (int i = 0; i < targets.length; i++) {
      if (i > 0) {
        models.append(',');
      }
      int frequency = Integer.parseInt(targets[i].substring(targets[i].indexOf('_') + 1));
      String used = targets[i].startsWith("dS11") ? constant : tree;
      models
          .append("{\"target\":\"")
          .append(targets[i])
          .append("\",\"frequency_mhz\":")
          .append(frequency)
          .append(",\"known_error_mae\":0.01,\"impute_median\":[")
          .append(medians)
          .append("],\"trees\":[")
          .append(used)
          .append("]}");
    }
    return "{"
        + "\"format\":\"freerouting-rf-surrogate\","
        + "\"version\":1,"
        + "\"model_id\":\"v23_measured\","
        + "\"licence\":\"test\","
        + "\"feature_names\":["
        + names
        + "],"
        + "\"imputation\":{\"method\":\"train median\",\"median\":["
        + medians
        + "]},"
        + "\"supported_frequencies_mhz\":[145,435,870,1296],"
        + "\"frequency_tolerance\":0.05,"
        + "\"training_range\":["
        + ranges
        + "],"
        + "\"models\":["
        + models
        + "],"
        + "\"checksum_sha256\": \""
        + checksum
        + "\"}";
  }
}
