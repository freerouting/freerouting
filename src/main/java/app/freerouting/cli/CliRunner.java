package app.freerouting.cli;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.analytics.model.JobLifecycleStatus;
import app.freerouting.core.BoardFileDetails;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.facade.CancellationToken;
import app.freerouting.core.facade.HeadlessRoutingProgressListener;
import app.freerouting.core.facade.HeadlessRoutingResult;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.FileFormat;
import app.freerouting.io.MultiOutputGenerator;
import app.freerouting.io.kicad.KiCadJsonWriter;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.CliDeprecationWarnings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.KiCadProjectSettings;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Executes a batch CLI routing job from command line arguments and settings. */
public final class CliRunner {

  private CliRunner() {}

  /**
   * Runs the batch routing process based on the configured input and output files.
   *
   * @param globalSettings the configured global settings
   * @return true if the job completed cleanly with exit code 0, false otherwise
   */
  public static boolean initializeCli(GlobalSettings globalSettings) {
    return initializeCli(globalSettings, System.out);
  }

  static boolean initializeCli(GlobalSettings globalSettings, PrintStream progressOutput) {
    if ((globalSettings.initialInputFile == null) || (globalSettings.initialOutputFile == null)) {
      FRLogger.error(
          "Both an input file and an output file must be specified with command line arguments "
              + "if you are running in CLI mode.",
          null);
      globalSettings.cliExitCode = 1;
      return false;
    }

    UUID sessionId =
        globalSettings.userProfileSettings != null
                && globalSettings.userProfileSettings.userId != null
                && !globalSettings.userProfileSettings.userId.isBlank()
            ? UUID.fromString(globalSettings.userProfileSettings.userId)
            : UUID.randomUUID();

    RoutingJob routingJob = new RoutingJob(sessionId);
    routingJob.startedAt = Instant.now();

    try {
      routingJob.setInput(globalSettings.initialInputFile);
    } catch (Exception e) {
      FRLogger.error("Couldn't load the input file '" + globalSettings.initialInputFile + "'", e);
    }

    if (routingJob.input == null) {
      FRLogger.warn(
          "Couldn't read the input file '" + globalSettings.initialInputFile + "', aborting.");
      globalSettings.cliExitCode = 1;
      return false;
    }

    var desiredOutputFile = new File(globalSettings.initialOutputFile);
    if (desiredOutputFile.exists()) {
      if (!desiredOutputFile.delete()) {
        FRLogger.warn("Couldn't delete the file '" + globalSettings.initialOutputFile + "'");
      }
    }

    routingJob.tryToSetOutputFile(new File(globalSettings.initialOutputFile));

    var settingsMerger =
        globalSettings.settingsMergerProtype != null
            ? globalSettings.settingsMergerProtype.clone()
            : new SettingsMerger(new DefaultSettings());

    if (routingJob.input.format != FileFormat.DSN
        && routingJob.input.format != FileFormat.KICAD_DESIGN_JSON) {
      FRLogger.warn("Only DSN and JSON formats are supported as an input.");
      routingJob.state = RoutingJobState.INVALID;
      globalSettings.cliExitCode = 1;
      return false;
    }

    // Explicit or adjacent rules file
    if (globalSettings.initialRulesFile != null) {
      try {
        routingJob.setRules(globalSettings.initialRulesFile);
      } catch (Exception e) {
        FRLogger.warn(
            "Couldn't load rules file '"
                + globalSettings.initialRulesFile
                + "': "
                + e.getMessage());
      }
    } else if (routingJob.input.format == FileFormat.DSN
        && routingJob.input.getDirectoryPath() != null
        && !routingJob.input.getDirectoryPath().isBlank()) {
      // Auto-discover adjacent <boardname>.rules
      String baseName = routingJob.input.getFilename();
      if (baseName.lastIndexOf('.') > 0) {
        baseName = baseName.substring(0, baseName.lastIndexOf('.'));
      }
      File autoRules = new File(routingJob.input.getDirectoryPath(), baseName + ".rules");
      if (autoRules.exists()) {
        try {
          routingJob.setRules(autoRules);
          CliDeprecationWarnings.warnAutoDiscoveredRulesFile(autoRules.getPath());
        } catch (Exception e) {
          FRLogger.warn(
              "Failed to read adjacent rules file '"
                  + autoRules.getPath()
                  + "': "
                  + e.getMessage());
        }
      }
    }

    // KiCad files named like the design that lie next to it are not loaded unless given with -de
    // or enabled with feature_flags.load_adjacent_files: load them, or say how to.
    globalSettings.loadOrWarnAboutAdjacentKiCadFiles();

    byte[] kicadDruBytes = readOptionalSidecar(globalSettings.initialKiCadDesignRulesFile);
    if (globalSettings.initialKiCadDesignRulesFile != null && kicadDruBytes == null) {
      globalSettings.cliExitCode = 1;
      return false;
    }
    byte[] kicadProBytes = readOptionalSidecar(globalSettings.initialKiCadProjectFile);
    if (globalSettings.initialKiCadProjectFile != null && kicadProBytes == null) {
      globalSettings.cliExitCode = 1;
      return false;
    }
    byte[] kicadPcbBytes = readOptionalSidecar(globalSettings.initialKiCadBoardFile);
    if (globalSettings.initialKiCadBoardFile != null && kicadPcbBytes == null) {
      globalSettings.cliExitCode = 1;
      return false;
    }

    // Optional initial session (SES or KiCad JSON)
    byte[] sessionData = null;
    String sessionFilename = null;
    if (routingJob.initialSession != null && routingJob.initialSession.getData() != null) {
      sessionData = routingJob.initialSession.getData().readAllBytes();
      sessionFilename = routingJob.initialSession.getFilename();
    } else if (globalSettings.designSessionFilename != null) {
      File sessionFile = new File(globalSettings.designSessionFilename);
      if (sessionFile.exists()) {
        try {
          sessionData = Files.readAllBytes(sessionFile.toPath());
          sessionFilename = sessionFile.getName();
        } catch (IOException e) {
          FRLogger.warn("Failed to read session file: " + sessionFile.getPath());
        }
      } else {
        FRLogger.warn("Session file not found: " + globalSettings.designSessionFilename);
      }
    }

    routingJob.drcSettings = globalSettings.drcSettings.clone();

    HeadlessRoutingSession session;
    try {
      HeadlessRoutingSession.Builder sessionBuilder =
          HeadlessRoutingSession.builder()
              .routingJob(routingJob)
              .baseSettingsMerger(settingsMerger)
              .designBytes(routingJob.input.getData().readAllBytes())
              .designName(routingJob.input.getFilename());

      if (routingJob.rules != null && routingJob.rules.getData() != null) {
        sessionBuilder
            .rulesBytes(routingJob.rules.getData().readAllBytes())
            .rulesName(routingJob.rules.getFilename());
      }
      if (sessionData != null && sessionData.length > 0) {
        sessionBuilder.sessionBytes(sessionData).sessionName(sessionFilename);
      }
      if (kicadDruBytes != null) {
        sessionBuilder
            .kicadDesignRulesBytes(kicadDruBytes)
            .kicadDesignRulesName(
                Path.of(globalSettings.initialKiCadDesignRulesFile).getFileName().toString());
      }
      if (kicadProBytes != null) {
        sessionBuilder
            .kicadProjectBytes(kicadProBytes)
            .kicadProjectName(
                Path.of(globalSettings.initialKiCadProjectFile).getFileName().toString());
      }
      if (kicadPcbBytes != null) {
        sessionBuilder
            .kicadBoardBytes(kicadPcbBytes)
            .kicadBoardName(Path.of(globalSettings.initialKiCadBoardFile).getFileName().toString());
      }

      session = sessionBuilder.prepare();
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      FRLogger.error("Failed to prepare headless routing session: " + e.getMessage(), e);
      globalSettings.cliExitCode = 1;
      return false;
    }

    // Graceful cancellation setup: bounded wait on SIGINT
    CountDownLatch completionLatch = new CountDownLatch(1);
    AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    CancellationToken cancellationToken = shutdownRequested::get;

    Thread shutdownHook =
        new Thread(
            () -> {
              shutdownRequested.set(true);
              try {
                // Give engine up to 5 seconds to unwind, save partial output, and flush analytics
                completionLatch.await(5000, TimeUnit.MILLISECONDS);
              } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
              }
            },
            "cli-shutdown-hook");
    Runtime.getRuntime().addShutdownHook(shutdownHook);

    boolean ndjsonEnabled =
        globalSettings.cliSettings.progressFormat == CliApplicationSettings.ProgressFormat.NDJSON;
    HeadlessRoutingProgressListener progressListener =
        ndjsonEnabled
            ? new NdjsonProgressListener(
                routingJob, progressOutput != null ? progressOutput : System.out)
            : null;

    boolean outputWritten;
    int cliExitCode;
    try {
      HeadlessRoutingResult result =
          session.route(cancellationToken, progressListener, false, false);

      routingJob.finishedAt = Instant.now();

      if (result.board() != null) {
        routingJob.board = result.board();
      }

      // Serialize primary output directly via core/io without management.jobs
      populateCliOutput(routingJob);
      outputWritten = writeCliOutputIfAvailable(globalSettings, routingJob);

      cliExitCode = computeCliExitCode(routingJob, outputWritten);
      writeCliResultManifestIfRequested(globalSettings, routingJob, outputWritten, cliExitCode);

      if (!ndjsonEnabled
          && outputWritten
          && (globalSettings.statistics.jobsCompleted >= 5)
          && globalSettings.userProfileSettings.userEmail.isEmpty()) {
        String nl = System.lineSeparator();
        IO.println(
            nl
                + "╔══════════════════════════════════════════════════════════════════╗"
                + nl
                + "║           Thank you for using Freerouting!                       ║"
                + nl
                + "║                                                                  ║"
                + nl
                + "║  If you would like to support the project, please visit          ║"
                + nl
                + "║  https://www.freerouting.app/donate.html                         ║"
                + nl
                + "║  Every contribution helps keep this project open and active!     ║"
                + nl
                + "╚══════════════════════════════════════════════════════════════════╝");
      }

      try {
        JobLifecycleStatus status =
            switch (routingJob.state) {
              case COMPLETED ->
                  (cliExitCode == 0 ? JobLifecycleStatus.SUCCEEDED : JobLifecycleStatus.FAILED);
              case TIMED_OUT -> JobLifecycleStatus.TIMED_OUT;
              case CANCELLED -> JobLifecycleStatus.CANCELLED;
              default -> JobLifecycleStatus.FAILED;
            };
        String failureReason =
            cliExitCode != 0
                ? "CLI exit code " + cliExitCode + " (" + routingJob.state + ")"
                : null;
        var stats = routingJob.board != null ? routingJob.board.getStatistics() : null;
        Integer netsTotal = stats != null && stats.nets != null ? stats.nets.totalCount : null;
        Integer netsIncomplete =
            stats != null && stats.connections != null ? stats.connections.incompleteCount : null;
        Integer clearanceViolations =
            stats != null && stats.clearanceViolations != null
                ? stats.clearanceViolations.totalCount
                : null;
        Float normalizedScore =
            stats != null && routingJob.routerSettings != null
                ? stats.getRouterScore(routingJob.routerSettings)
                : null;
        int totalPasses =
            routingJob.routerSettings != null
                    && routingJob.routerSettings.autorouter.maxPasses != null
                ? routingJob.routerSettings.autorouter.maxPasses
                : 0;
        double runtimeSeconds =
            routingJob.startedAt != null
                ? java.time.Duration.between(routingJob.startedAt, java.time.Instant.now())
                        .toMillis()
                    / 1000.0
                : 0.0;
        String inputBasename =
            java.nio.file.Path.of(globalSettings.initialInputFile).getFileName().toString();

        FRTelemetry.recordBatchJobSummary(
            routingJob.id.toString(),
            sessionId.toString(),
            inputBasename,
            cliExitCode,
            status,
            failureReason,
            netsTotal,
            netsIncomplete,
            clearanceViolations,
            normalizedScore,
            totalPasses,
            runtimeSeconds,
            routingJob.resourceUsage.cpuTimeUsed,
            routingJob.resourceUsage.peakMemoryUsed,
            routingJob.getDetectedHost(),
            null);
        FRTelemetry.flush(1500);
      } catch (Throwable ex) {
        FRLogger.warn("Failed to record batch job summary: " + ex.getMessage());
      }
    } finally {
      completionLatch.countDown();
      try {
        Runtime.getRuntime().removeShutdownHook(shutdownHook);
      } catch (IllegalStateException _) {
        // Shutdown already started, hook removal is impossible and harmless
      }
    }

    globalSettings.cliExitCode = cliExitCode;
    return cliExitCode == 0;
  }

  private static void populateCliOutput(RoutingJob job) {
    try {
      if (job.board == null) {
        throw new IOException("The final routing board is unavailable");
      }
      if (job.output == null) {
        job.output = new BoardFileDetails(job.board);
        job.output.addUpdatedEventListener(_ -> job.fireOutputUpdatedEvent());
        String name = job.input != null ? job.input.getFilenameWithoutExtension() : job.name;
        if (job.input != null && job.input.format == FileFormat.KICAD_DESIGN_JSON) {
          job.output.format = FileFormat.KICAD_SESSION_JSON;
          job.output.setFilename(name + ".json");
        } else {
          job.output.format = FileFormat.SES;
          job.output.setFilename(name + ".ses");
        }
      }
      byte[] bytes;
      if (job.output.format == FileFormat.KICAD_SESSION_JSON) {
        bytes =
            KiCadJsonWriter.write(job.board, job.name)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
      } else if (job.output.format == FileFormat.SES || job.output.format == FileFormat.SCR) {
        var outResult =
            MultiOutputGenerator.generateOutputs(
                job.board, job.name, java.util.Set.of(job.output.format), job.drcSettings, false);
        bytes = outResult.getFile(job.output.format);
      } else {
        throw new IOException("Unsupported routing output format");
      }
      if (bytes == null || bytes.length == 0) {
        throw new IOException("The current routing board produced empty output");
      }
      job.output.setData(bytes, BoardStatistics.extractUnroutedNetFailures(job.board));
    } catch (Exception error) {
      if (job.output != null) {
        job.output.invalidateData();
      }
      FRLogger.error("Couldn't save the output file.", error);
    }
  }

  private static byte[] readOptionalSidecar(String filePath) {
    if (filePath == null || filePath.isBlank()) {
      return null;
    }
    try {
      return Files.readAllBytes(Path.of(filePath));
    } catch (IOException e) {
      FRLogger.error("Couldn't read sidecar file '" + filePath + "': " + e.getMessage(), e);
      return null;
    }
  }

  /**
   * Reads the .kicad_pro given with the design, if any, and adds its settings to the merger.
   *
   * @return false if the file cannot be read
   */
  static boolean addKiCadProjectSettings(
      RoutingJob routingJob, String kicadProjectFile, SettingsMerger settingsMerger) {
    if (!routingJob.loadKiCadProject(kicadProjectFile)) {
      return false;
    }
    if (routingJob.kicadProject != null) {
      settingsMerger.addOrReplaceSources(new KiCadProjectSettings(routingJob.kicadProject));
    }
    return true;
  }

  /** Returns whether the CLI should stop waiting for routing updates. */
  public static boolean isCliTerminalState(RoutingJobState state) {
    return state != null && state.isTerminal();
  }

  /** Writes nonempty output for completed or timed-out jobs without overwriting with empty data. */
  public static boolean writeCliOutputIfAvailable(
      GlobalSettings globalSettings, RoutingJob routingJob) {
    var outputData = routingJob.output != null ? routingJob.output.getData() : null;
    if (outputData == null || outputData.available() == 0) {
      return false;
    }
    if (routingJob.state != RoutingJobState.COMPLETED
        && routingJob.state != RoutingJobState.TIMED_OUT
        && routingJob.state != RoutingJobState.CANCELLED) {
      return false;
    }

    boolean anyWritten = false;
    try {
      Path outputFilePath = Path.of(globalSettings.initialOutputFile);
      FRLogger.info(
          "Saving output file '"
              + outputFilePath.toAbsolutePath()
              + "' ("
              + routingJob.output.format
              + ")...");
      Files.write(outputFilePath, outputData.readAllBytes());
      if (Files.exists(outputFilePath) && Files.size(outputFilePath) > 0) {
        FRLogger.info(
            "Successfully saved output file '"
                + outputFilePath.toAbsolutePath()
                + "' ("
                + Files.size(outputFilePath)
                + " bytes).");
        anyWritten = true;
      }
    } catch (IOException e) {
      FRLogger.error("Couldn't save the output file '" + globalSettings.initialOutputFile + "'", e);
    }

    if (globalSettings.additionalOutputFiles != null
        && !globalSettings.additionalOutputFiles.isEmpty()
        && routingJob.board != null) {
      for (String addPathStr : globalSettings.additionalOutputFiles) {
        try {
          Path addPath = Path.of(addPathStr);
          FileFormat fmt = RoutingJob.getFileFormat(addPath);
          if (fmt == FileFormat.UNKNOWN) {
            String lower = addPathStr.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".drc.json") || lower.endsWith(".drc")) {
              fmt = FileFormat.DRC_JSON;
            }
          }
          if (fmt != FileFormat.UNKNOWN) {
            var outResult =
                app.freerouting.io.MultiOutputGenerator.generateOutputs(
                    routingJob.board,
                    routingJob.name,
                    java.util.Set.of(fmt),
                    routingJob.drcSettings,
                    false);
            byte[] bytes = outResult.getFile(fmt);
            if (bytes != null) {
              if (addPath.getParent() != null) {
                Files.createDirectories(addPath.getParent());
              }
              Files.write(addPath, bytes);
              FRLogger.info(
                  "Successfully saved additional output file '"
                      + addPath.toAbsolutePath()
                      + "' ("
                      + Files.size(addPath)
                      + " bytes).");
              anyWritten = true;
            }
          }
        } catch (Exception ex) {
          FRLogger.error("Failed to write additional output file '" + addPathStr + "'", ex);
        }
      }
    }

    return anyWritten;
  }

  public static int computeCliExitCode(RoutingJob routingJob, boolean outputWritten) {
    if (routingJob.state == RoutingJobState.COMPLETED && outputWritten) {
      return 0;
    }
    if (routingJob.state == RoutingJobState.TIMED_OUT && outputWritten) {
      return 0;
    }
    return 1;
  }

  public static void writeCliResultManifestIfRequested(
      GlobalSettings globalSettings, RoutingJob routingJob, boolean outputWritten, int exitCode) {
    if (routingJob.routerSettings == null
        || routingJob.routerSettings.resultJsonPath == null
        || routingJob.routerSettings.resultJsonPath.isBlank()) {
      return;
    }
    try {
      RoutingResultManifest manifest =
          RoutingResultManifest.fromJob(
              routingJob,
              globalSettings.initialInputFile,
              outputWritten,
              exitCode,
              globalSettings.runtimeEnvironment.getCpuScore());
      RoutingResultManifest.write(Path.of(routingJob.routerSettings.resultJsonPath), manifest);
    } catch (IOException e) {
      FRLogger.error(
          "Couldn't write routing result manifest to '"
              + routingJob.routerSettings.resultJsonPath
              + "'",
          e);
    }
  }
}
