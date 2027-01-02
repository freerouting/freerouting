package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.core.RfSurrogateModelLoader;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.rules.RfSurrogateFeatures;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RfNeuralSesIdentityTest extends RoutingFixtureTest {

  @Test
  void settingsOffKeepTheSesByteIdenticalAndRepeatable() throws Exception {
    byte[] first = routeSes(false);
    byte[] second = routeSes(false);
    byte[] explicitOff = routeSes(true);
    assertArrayEquals(first, second);
    assertArrayEquals(first, explicitOff);
  }

  @Test
  void aLoadedModelWithNeuralFlagsOffKeepsTheSesByteIdentical(@TempDir Path tempDir)
      throws Exception {
    Path model = tempDir.resolve("tiny.json");
    Files.writeString(model, signedTinyJson(), StandardCharsets.UTF_8);
    RfSurrogateModelLoader.load(model);
    byte[] withoutModel = routeSes(false);
    TestingSettings settings = boundedSettings();
    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.surrogateModel = model.toString();
    job.routerSettings.rf.neuralRouting = false;
    job.routerSettings.rf.neuralPlacement = false;
    runRoutingJob(job);
    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(job.board, ses, "Issue508-DAC2020_bm01.dsn");
    assertArrayEquals(withoutModel, ses.toByteArray());
  }

  private byte[] routeSes(boolean setFlagsOff) throws Exception {
    TestingSettings settings = boundedSettings();
    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    job.routerSettings.maxThreads = 1;
    if (setFlagsOff) {
      job.routerSettings.rf.neuralRouting = false;
      job.routerSettings.rf.neuralPlacement = false;
      job.routerSettings.rf.layoutSuggestion = false;
    }
    runRoutingJob(job);
    assertEquals(false, Boolean.TRUE.equals(job.routerSettings.rf.neuralRouting));
    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(job.board, ses, "Issue508-DAC2020_bm01.dsn");
    return ses.toByteArray();
  }

  private static TestingSettings boundedSettings() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(2);
    settings.setJobTimeoutString("00:01:00");
    return settings;
  }

  private static String signedTinyJson() {
    String unsigned = tinyJson("0".repeat(64));
    try {
      String checksum =
          HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(unsigned.getBytes(StandardCharsets.UTF_8)));
      return tinyJson(checksum);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String tinyJson(String checksum) {
    StringBuilder names = new StringBuilder();
    StringBuilder medians = new StringBuilder();
    StringBuilder ranges = new StringBuilder();
    for (int i = 0; i < RfSurrogateFeatures.FEATURE_NAMES.length; i++) {
      if (i > 0) {
        names.append(',');
        medians.append(',');
      }
      names.append('"').append(RfSurrogateFeatures.FEATURE_NAMES[i]).append('"');
      medians.append(i == 0 ? "1.0" : "0.0");
      if (i > 0) {
        ranges.append(',');
      }
      ranges
          .append("{\"name\":\"")
          .append(RfSurrogateFeatures.FEATURE_NAMES[i])
          .append("\",\"min\":-1000,\"max\":1000,\"missing_rows\":0}");
    }
    String tree =
        "{\"nodes\":["
            + "{\"feature\":0,\"threshold\":2.0,\"left\":1,\"right\":2,\"default_left\":true,"
            + "\"missing_type\":\"None\",\"decision\":\"<=\"},"
            + "{\"leaf\":0.25},"
            + "{\"leaf\":-0.5}]}";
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
      models
          .append("{\"target\":\"")
          .append(targets[i])
          .append("\",\"frequency_mhz\":")
          .append(frequency)
          .append(",\"known_error_mae\":0.01,\"impute_median\":[")
          .append(medians)
          .append("],\"trees\":[")
          .append(tree)
          .append("]}");
    }
    return "{"
        + "\"format\":\"freerouting-rf-surrogate\","
        + "\"version\":1,"
        + "\"model_id\":\"tiny-test\","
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
        + "\"ideal_s11\":{"
        + "\"VHF\":{\"145\":0.6,\"870\":1.0},"
        + "\"UHF\":{\"145\":0.9,\"870\":0.8},"
        + "\"VHF+UHF\":{\"145\":0.9,\"870\":0.8}"
        + "},"
        + "\"models\":["
        + models
        + "],"
        + "\"checksum_sha256\": \""
        + checksum
        + "\"}";
  }
}
