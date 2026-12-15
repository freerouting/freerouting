package app.freerouting.cli;

import app.freerouting.core.RoutingJob;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.kicad.KiCadDrcReport;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Executes a Design Rules Check (DRC) on a board without autorouting. */
public final class DrcRunner {

  private DrcRunner() {}

  /**
   * Initializes and executes DRC analysis based on GlobalSettings.
   *
   * @param globalSettings the configured global settings
   * @return true if DRC completed successfully, false otherwise
   */
  public static boolean initializeDrc(GlobalSettings globalSettings) {
    if (globalSettings.initialInputFile == null) {
      FRLogger.error("An input file must be specified with -de argument in DRC mode.", null);
      return false;
    }

    UUID sessionId = UUID.fromString(globalSettings.userProfileSettings.userId);
    RoutingJob drcJob = new RoutingJob(sessionId);
    drcJob.drc = globalSettings.drcReportFile;
    drcJob.drcSettings = globalSettings.drcSettings;

    Path inputPath = Path.of(globalSettings.initialInputFile);
    String sourceFileName = inputPath.getFileName().toString();
    byte[] designBytes;
    try {
      FRLogger.info("Loading DSN file for DRC: " + globalSettings.initialInputFile);
      designBytes = Files.readAllBytes(inputPath);
    } catch (Exception e) {
      FRLogger.error("Couldn't load the input file '" + globalSettings.initialInputFile + "'", e);
      return false;
    }

    HeadlessRoutingSession.Builder sessionBuilder =
        HeadlessRoutingSession.builder()
            .routingJob(drcJob)
            .designBytes(designBytes)
            .designName(sourceFileName)
            .baseSettingsMerger(globalSettings.settingsMergerProtype);

    if (globalSettings.initialRulesFile != null) {
      File rulesFile = new File(globalSettings.initialRulesFile);
      if (rulesFile.exists()) {
        try {
          FRLogger.info("Loading RULES file for DRC: " + globalSettings.initialRulesFile);
          sessionBuilder
              .rulesBytes(Files.readAllBytes(rulesFile.toPath()))
              .rulesName(rulesFile.getName());
        } catch (IOException e) {
          FRLogger.error("Failed to load RULES file for DRC", e);
        }
      } else {
        FRLogger.warn("RULES file for DRC not found: " + globalSettings.initialRulesFile);
      }
    }

    if (globalSettings.designSessionFilename != null) {
      File sessionFile = new File(globalSettings.designSessionFilename);
      if (sessionFile.exists()) {
        try {
          FRLogger.info("Loading session file for DRC: " + globalSettings.designSessionFilename);
          sessionBuilder
              .sessionBytes(Files.readAllBytes(sessionFile.toPath()))
              .sessionName(sessionFile.getName());
        } catch (IOException e) {
          FRLogger.error("Failed to load session file for DRC", e);
        }
      } else {
        FRLogger.warn("Session file for DRC not found: " + globalSettings.designSessionFilename);
      }
    }

    HeadlessRoutingSession session;
    try {
      session = sessionBuilder.prepare();
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      FRLogger.error("Failed to load board for DRC check: " + e.getMessage(), e);
      return false;
    }

    DesignRulesChecker drcChecker =
        new DesignRulesChecker(session.board(), globalSettings.drcSettings);

    String coordinateUnit = "mm";
    KiCadDrcReport report = drcChecker.generateReport(sourceFileName, coordinateUnit);

    try {
      var routerSettings = session.routerSettings();
      var finalStats = session.board().getStatistics();
      report.qualityScore = (double) finalStats.getRouterScore(routerSettings);
      report.optimizerScore = (double) finalStats.getOptimizerScore(routerSettings);
    } catch (Exception e) {
      FRLogger.warn("Failed to calculate quality score for DRC report: " + e.getMessage());
    }

    String drcReportJson = app.freerouting.util.gson.GsonProvider.GSON.toJson(report);

    if (drcJob.drc != null) {
      String outputFileName = drcJob.drc.getAbsolutePath();
      try {
        Path outputFilePath = Path.of(outputFileName);
        Files.write(outputFilePath, drcReportJson.getBytes(StandardCharsets.UTF_8));
        FRLogger.info("DRC report written to: " + outputFileName);
      } catch (IOException e) {
        FRLogger.error("Couldn't save the DRC report to '" + outputFileName + "'", e);
        return false;
      }
    } else {
      System.out.println(drcReportJson);
    }

    return true;
  }
}
