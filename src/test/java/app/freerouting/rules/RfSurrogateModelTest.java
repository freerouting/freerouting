package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.RfSurrogateModelLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tiny made-up forest. No trained weights are stored in the repository. */
class RfSurrogateModelTest {

  @Test
  void tinyForestMatchesTheHandEvaluationAndMissingValuesUseTheMedian() {
    RfSurrogateModel model = tinyModel();
    double[] features = new double[RfSurrogateModel.FEATURE_COUNT];
    features[0] = 1.0;
    assertEquals(0.25, model.predict("dS11_145", features), 0.0);
    features[0] = 3.0;
    assertEquals(-0.5, model.predict("dS11_145", features), 0.0);
    features[0] = Double.NaN;
    assertEquals(0.25, model.predict("dS11_145", features), 0.0);
  }

  @Test
  void loaderAcceptsValidTinyFileAndRejectsDamagedFile(@TempDir Path tempDir) throws Exception {
    Path good = tempDir.resolve("tiny.json");
    Files.writeString(good, signedTinyJson(), StandardCharsets.UTF_8);
    RfSurrogateModel model = RfSurrogateModelLoader.load(good);
    assertEquals("tiny-test", model.modelId());
    assertEquals(145, model.nearestFrequencyMhz(145.0));
    assertEquals(null, model.nearestFrequencyMhz(200.0));

    Path damaged = tempDir.resolve("damaged.json");
    Files.writeString(damaged, "{\"format\":\"nope\"}", StandardCharsets.UTF_8);
    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> RfSurrogateModelLoader.load(damaged));
    assertTrue(
        error.getMessage().contains("unsupported") || error.getMessage().contains("missing"));
  }

  @Test
  void geometryVectorKeepsMissingComponentMovesAtZeroAndDoesNotInventWidth() {
    RfSurrogateModel model = tinyModel();
    RfSurrogateFeatures.Geometry geometry =
        new RfSurrogateFeatures.Geometry(
            List.of(
                new RfSurrogateFeatures.Segment(0, 0, 10, 0, 0.3, "RF", "through"),
                new RfSurrogateFeatures.Segment(10, 0, 10, 5, 0.3, "RF", "through")),
            List.of(new RfSurrogateFeatures.ViaPoint(1, 1, "GND")),
            List.of(new RfSurrogateFeatures.Footprint("U1", 0, 0, 0, "top")),
            List.of(new RfSurrogateFeatures.Footprint("U1", 0, 0, 0, "top")),
            java.util.Map.of(),
            "VHF");
    double[] vector = RfSurrogateFeatures.vector(geometry, model);
    assertEquals(15.0, vector[0], 1.0e-12);
    assertEquals(1.0, vector[1], 0.0);
    assertEquals(0.0, vector[40], 0.0);
    assertEquals(0.0, vector[43], 0.0);
    assertEquals(0.0, vector[45], 0.0);
    assertEquals("VHF", RfSurrogateFeatures.bandKey("VHF"));
    assertEquals("UHF", RfSurrogateFeatures.bandKey("2.4 GHz"));
  }

  private static RfSurrogateModel tinyModel() {
    return RfSurrogateModelLoader.parse(signedTinyJson(), "memory");
  }

  private static String signedTinyJson() {
    String unsigned = tinyJson("0".repeat(64));
    // The loader restores the checksum field with one space after the colon.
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
