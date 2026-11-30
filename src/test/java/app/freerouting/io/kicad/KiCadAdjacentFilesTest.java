package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.freerouting.settings.GlobalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The KiCad files next to a design that were not given with it are used as if given. */
class KiCadAdjacentFilesTest {

  @TempDir Path dir;

  private String design() throws Exception {
    return Files.writeString(dir.resolve("board.dsn"), "(pcb board)").toString();
  }

  @Test
  void aProjectNextToTheDesignIsFound() throws Exception {
    String design = design();
    Path project = Files.writeString(dir.resolve("board.kicad_pro"), "{}");
    // another board of the same folder is not this design's project
    Files.writeString(dir.resolve("other.kicad_pro"), "{}");

    assertEquals(List.of(project), KiCadAdjacentFiles.notGiven(design, null, null, null));
  }

  @Test
  void theSettingsTakeTheAdjacentFilesThatWereNotGiven() throws Exception {
    Path project = Files.writeString(dir.resolve("board.kicad_pro"), "{}");
    Path rules = Files.writeString(dir.resolve("board.kicad_dru"), "(version 1)");
    Path board = Files.writeString(dir.resolve("board.kicad_pcb"), "(kicad_pcb)");

    GlobalSettings alone = new GlobalSettings();
    alone.initialInputFile = design();
    alone.useAdjacentKiCadFiles();
    assertEquals(project.toString(), alone.initialKiCadProjectFile);
    assertEquals(rules.toString(), alone.initialKiCadDesignRulesFile);
    assertEquals(board.toString(), alone.initialKiCadBoardFile);

    // a file given with -de is never replaced by the adjacent one
    GlobalSettings given = new GlobalSettings();
    given.initialInputFile = design();
    given.initialKiCadProjectFile = "elsewhere.kicad_pro";
    given.useAdjacentKiCadFiles();
    assertEquals("elsewhere.kicad_pro", given.initialKiCadProjectFile);
    assertEquals(rules.toString(), given.initialKiCadDesignRulesFile);
  }

  @Test
  void aDesignWithNothingNextToItKeepsItsSettings() throws Exception {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = design();
    settings.useAdjacentKiCadFiles();

    assertNull(settings.initialKiCadProjectFile);
    assertNull(settings.initialKiCadDesignRulesFile);
    assertNull(settings.initialKiCadBoardFile);
  }

  @Test
  void aFileGivenWithTheDesignIsNotLookedFor() throws Exception {
    String design = design();
    Path project = Files.writeString(dir.resolve("board.kicad_pro"), "{}");
    Path rules = Files.writeString(dir.resolve("board.kicad_dru"), "(version 1)");
    Path board = Files.writeString(dir.resolve("board.kicad_pcb"), "(kicad_pcb)");

    assertEquals(
        List.of(project, rules, board), KiCadAdjacentFiles.notGiven(design, null, null, null));
    assertEquals(
        List.of(rules, board), KiCadAdjacentFiles.notGiven(design, null, project.toString(), null));
    // a project given from another folder counts as given
    assertEquals(
        List.of(rules), KiCadAdjacentFiles.notGiven(design, null, "elsewhere.kicad_pro", "b"));
    assertEquals(
        List.of(),
        KiCadAdjacentFiles.notGiven(
            design, rules.toString(), project.toString(), board.toString()));
  }

  @Test
  void onlyADsnDesignIsLookedAt() throws Exception {
    Files.writeString(dir.resolve("board.kicad_pro"), "{}");
    String session = Files.writeString(dir.resolve("board.ses"), "(session board)").toString();

    assertEquals(List.of(), KiCadAdjacentFiles.notGiven(session, null, null, null));
    assertEquals(List.of(), KiCadAdjacentFiles.notGiven(null, null, null, null));
  }

  @Test
  void theExtensionOfTheDesignMayBeInUpperCase() throws Exception {
    String design = Files.writeString(dir.resolve("BOARD.DSN"), "(pcb board)").toString();
    Path project = Files.writeString(dir.resolve("BOARD.kicad_pro"), "{}");

    assertEquals(List.of(project), KiCadAdjacentFiles.notGiven(design, null, null, null));
  }
}
