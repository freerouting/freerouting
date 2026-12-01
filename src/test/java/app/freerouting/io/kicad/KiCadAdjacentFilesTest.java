package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.freerouting.settings.GlobalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The KiCad files next to a design that were not given with it are named, never loaded. */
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
  void theAdjacentFilesAreNotLoadedButTheWarningGivesTheArgument() throws Exception {
    Files.writeString(dir.resolve("board.kicad_pro"), "{}");
    Files.writeString(dir.resolve("board.kicad_pcb"), "(kicad_pcb)");

    GlobalSettings alone = new GlobalSettings();
    String design = design();
    alone.initialInputFile = design;
    String argument = alone.warnAboutAdjacentKiCadFiles();

    // the inputs stay those given with -de
    assertNull(alone.initialKiCadProjectFile);
    assertNull(alone.initialKiCadDesignRulesFile);
    assertNull(alone.initialKiCadBoardFile);
    assertEquals(
        design + "+" + dir.resolve("board.kicad_pro") + "+" + dir.resolve("board.kicad_pcb"),
        argument);
  }

  @Test
  void theArgumentKeepsTheFilesGivenWithTheDesign() throws Exception {
    Files.writeString(dir.resolve("board.kicad_dru"), "(version 1)");

    GlobalSettings given = new GlobalSettings();
    String design = design();
    given.initialInputFile = design;
    given.designSessionFilename = "board.ses";
    given.initialRulesFile = "board.rules";
    given.initialKiCadProjectFile = "elsewhere.kicad_pro";
    String argument = given.warnAboutAdjacentKiCadFiles();

    assertEquals("elsewhere.kicad_pro", given.initialKiCadProjectFile);
    assertNull(given.initialKiCadDesignRulesFile);
    assertEquals(
        design + "+board.ses+board.rules+elsewhere.kicad_pro+" + dir.resolve("board.kicad_dru"),
        argument);
  }

  @Test
  void anArgumentWithASpaceIsQuoted() throws Exception {
    Path folder = Files.createDirectory(dir.resolve("my boards"));
    String design = Files.writeString(folder.resolve("board.dsn"), "(pcb board)").toString();
    Files.writeString(folder.resolve("board.kicad_pro"), "{}");

    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = design;

    assertEquals(
        "\"" + design + "+" + folder.resolve("board.kicad_pro") + "\"",
        settings.warnAboutAdjacentKiCadFiles());
  }

  @Test
  void aDesignWithNothingNextToItGivesNoWarning() throws Exception {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = design();

    assertNull(settings.warnAboutAdjacentKiCadFiles());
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

  @Test
  void pathsContainingPlusUseSpaceSeparatedArguments() throws Exception {
    Path folder = Files.createDirectory(dir.resolve("rev1+rev2"));
    String design = Files.writeString(folder.resolve("board.dsn"), "(pcb board)").toString();
    Path project = Files.writeString(folder.resolve("board.kicad_pro"), "{}");

    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = design;

    String argument = settings.warnAboutAdjacentKiCadFiles();
    assertEquals(design + " " + project, argument);

    // Verify the space-separated suggestion round-trips cleanly through CLI parsing
    GlobalSettings parsed = new GlobalSettings();
    parsed.applyCommandLineArguments(new String[] {"-de", design, project.toString()});
    assertEquals(design, parsed.initialInputFile);
    assertEquals(project.toString(), parsed.initialKiCadProjectFile);
  }

  @Test
  void pathsContainingPlusAndSpaceQuoteEachToken() throws Exception {
    Path folder = Files.createDirectory(dir.resolve("my rev1+rev2"));
    String design = Files.writeString(folder.resolve("board.dsn"), "(pcb board)").toString();
    Path project = Files.writeString(folder.resolve("board.kicad_pro"), "{}");

    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = design;

    assertEquals("\"" + design + "\" \"" + project + "\"", settings.warnAboutAdjacentKiCadFiles());
  }
}
