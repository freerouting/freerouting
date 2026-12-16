package app.freerouting.gui.board;

import app.freerouting.core.RoutingJob;
import app.freerouting.gui.windows.board.WindowMessage;
import app.freerouting.io.kicad.KiCadAdjacentFiles;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.KiCadProjectSettings;
import app.freerouting.util.TextManager;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import javax.swing.JOptionPane;

/**
 * Offers, in the GUI, to load the KiCad files named like an opened DSN design and lying next to it
 * ({@code <boardname>.kicad_pro}, {@code .kicad_dru}, {@code .kicad_pcb}).
 *
 * <p>The DSN file does not carry the minimum track width, the custom rules or the zone fill rules
 * of the board, so a board routed without these files may fail the KiCad DRC. A warning in the log
 * is easily missed in the GUI: when such files exist, a confirmation dialog names them and asks
 * whether to load them. With {@code feature_flags.load_adjacent_files} they are loaded without
 * asking.
 */
final class AdjacentKiCadFilesPrompt {

  private AdjacentKiCadFilesPrompt() {}

  /**
   * Decides whether the adjacent files are loaded: always with {@code
   * feature_flags.load_adjacent_files}, otherwise if the user confirms the dialog. Without a
   * display, nothing is asked and nothing is loaded.
   *
   * @param adjacent the adjacent files that were not given with the design
   * @param globalSettings the settings holding the feature flag and the locale
   * @return true if the files are to be loaded
   */
  static boolean shouldLoad(List<Path> adjacent, GlobalSettings globalSettings) {
    if (adjacent.isEmpty()) {
      return false;
    }
    if (globalSettings.featureFlags.loadAdjacentFiles) {
      return true;
    }
    if (GraphicsEnvironment.isHeadless()) {
      return false;
    }
    TextManager tm = new TextManager(GuiManager.class, globalSettings.getCurrentLocale());
    String files =
        adjacent.stream()
            .map(file -> "    " + file.getFileName())
            .collect(Collectors.joining("\n"));
    int timeoutSeconds =
        (globalSettings.guiSettings != null)
            ? globalSettings.guiSettings.dialogConfirmationTimeout
            : -1;
    boolean confirmed =
        WindowMessage.confirm(
            tm.getText("adjacent_kicad_files_confirm", files),
            JOptionPane.YES_OPTION,
            timeoutSeconds);
    FRLogger.info(
        confirmed
            ? "The KiCad files next to the design are loaded, as confirmed in the dialog."
            : "The KiCad files next to the design are not loaded, as declined in the dialog.");
    return confirmed;
  }

  /**
   * Prepares the KiCad files of a design opened from the GUI (File menu or drag and drop): the
   * files of the previous design are dropped, and those lying next to a DSN design are loaded if
   * {@link #shouldLoad} says so. The router settings taken from a KiCad project follow.
   *
   * @param routingJob the job that the design is loaded into
   * @param design the opened design file
   * @param globalSettings the settings holding the feature flag and the locale
   * @param settingsMerger the settings merger of the board frame, or null
   */
  static void prepareOpenedDesign(
      RoutingJob routingJob,
      File design,
      GlobalSettings globalSettings,
      SettingsMerger settingsMerger) {
    routingJob.clearKiCadFiles();
    List<Path> adjacent = KiCadAdjacentFiles.notGiven(design.getPath(), null, null, null);
    if (shouldLoad(adjacent, globalSettings)) {
      for (Path file : adjacent) {
        FRLogger.info("Loading '" + file + "', found next to the design.");
        String name = file.toString();
        if (name.endsWith(".kicad_pro")) {
          routingJob.loadKiCadProject(name);
        } else if (name.endsWith(".kicad_dru")) {
          routingJob.loadKiCadDesignRules(name);
        } else {
          routingJob.loadKiCadBoardZones(name);
        }
      }
    }
    if (settingsMerger != null) {
      if (routingJob.kicadProject != null) {
        settingsMerger.addOrReplaceSources(new KiCadProjectSettings(routingJob.kicadProject));
      } else {
        settingsMerger.removeSources(KiCadProjectSettings.class);
      }
    }
  }
}
