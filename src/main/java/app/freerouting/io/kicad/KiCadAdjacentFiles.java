package app.freerouting.io.kicad;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The KiCad files that sit next to a Specctra design without having been given with it.
 *
 * <p>KiCad exports the DSN file into the folder of its project, next to the {@code .kicad_pro}, the
 * {@code .kicad_dru} and the {@code .kicad_pcb} of the board. A design given alone would be routed
 * without what the DSN file does not carry (the minimum track width, the custom rules, the zone
 * fills) and could fail the KiCad DRC while Freerouting reports no violation. This class finds the
 * files named like the design, so that a warning can name them with the -de argument that loads
 * them. They are never loaded unless given: the inputs of a run stay explicit.
 */
public final class KiCadAdjacentFiles {

  private KiCadAdjacentFiles() {}

  /**
   * The files named like the design, with a KiCad extension that was not given with it.
   *
   * @param designFile the design given with -de, or null
   * @param designRulesFile the .kicad_dru given with the design, or null
   * @param projectFile the .kicad_pro given with the design, or null
   * @param boardFile the .kicad_pcb given with the design, or null
   * @return the adjacent files that were not given, in the order project, design rules, board;
   *     empty if the design is not a DSN file
   */
  public static List<Path> notGiven(
      String designFile, String designRulesFile, String projectFile, String boardFile) {
    List<Path> result = new ArrayList<>();
    if (designFile == null || !designFile.toLowerCase(Locale.ROOT).endsWith(".dsn")) {
      return result;
    }
    Path design = Path.of(designFile);
    String name = design.getFileName().toString();
    String base = name.substring(0, name.length() - ".dsn".length());
    addIfPresent(result, design, base + ".kicad_pro", projectFile);
    addIfPresent(result, design, base + ".kicad_dru", designRulesFile);
    addIfPresent(result, design, base + ".kicad_pcb", boardFile);
    return result;
  }

  private static void addIfPresent(List<Path> result, Path design, String name, String given) {
    if (given != null) {
      return;
    }
    Path adjacent = design.resolveSibling(name);
    if (Files.isRegularFile(adjacent)) {
      result.add(adjacent);
    }
  }
}
