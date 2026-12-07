package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.BoardFileDetails;
import app.freerouting.io.FileFormat;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.sources.CliSettings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code -drc} checks the board under the same {@code --router.*} options the router would use.
 *
 * <p>The board carries a fixed via in the middle of an SMD pad of its own net. Without options, the
 * via-in-pad auto-detection lets the board's own vias decide, and the via is allowed. With {@code
 * --router.autorouter.via_in_pad=false}, the DRC must report it, as the router does.
 */
class DrcRunnerRouterSettingsTest {

  private static final String DSN_WITH_FIXED_VIA_IN_PAD =
      """
      (pcb drcviainpad (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 7000 6000)) (via V) (rule (width 150) (clearance 150)))
        (placement
          (component CA (place A 2000 3000 front 0)))
        (library
          (image CA (pin PA 1 0 0) (pin PA 2 2000 0))
          (padstack PA (shape (rect top -300 -300 300 300)) (attach off))
          (padstack V (shape (circle top 400)) (shape (circle bottom 400)) (attach off)))
        (network (net N (pins A-1 A-2)))
        (wiring (via V 2000 3000 (net N) (type fix))))
      """;

  private static int copperViolations(Path dir, String... cliArgs) throws Exception {
    Path dsn = dir.resolve("board.dsn");
    Files.writeString(dsn, DSN_WITH_FIXED_VIA_IN_PAD, StandardCharsets.UTF_8);
    Path report = dir.resolve("drc.json");
    Files.deleteIfExists(report);

    GlobalSettings settings = new GlobalSettings();
    settings.userProfileSettings.userId = UUID.randomUUID().toString();
    settings.initialInputFile = dsn.toString();
    settings.drcReportFile = new BoardFileDetails();
    settings.drcReportFile.format = FileFormat.DRC_JSON;
    settings.drcReportFile.setFilename(report.toString());
    settings.settingsMergerProtype.addOrReplaceSources(new CliSettings(cliArgs));

    assertTrue(DrcRunner.initializeDrc(settings), "DRC should complete");

    JsonObject json = JsonParser.parseString(Files.readString(report)).getAsJsonObject();
    int count = 0;
    for (var violation : json.getAsJsonArray("violations")) {
      String type = violation.getAsJsonObject().get("type").getAsString();
      if (!type.endsWith("_dangling")) {
        count++;
      }
    }
    return count;
  }

  @Test
  void viaInPadDecidedByTheBoardWithoutOptions(@TempDir Path dir) throws Exception {
    assertEquals(0, copperViolations(dir));
  }

  @Test
  void viaInPadFalseOnTheCommandLineReportsTheViaInPad(@TempDir Path dir) throws Exception {
    assertTrue(
        copperViolations(
                dir,
                "--router.autorouter.via_in_pad=false",
                "--router.autorouter.via_touching_pad=false")
            > 0,
        "-drc must apply --router.autorouter.via_in_pad=false like the router does");
  }
}
