package app.freerouting.cli.daemon;

import app.freerouting.cli.NdjsonProgressListener;
import app.freerouting.cli.daemon.transport.IpcChannel;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.facade.CancellationToken;
import app.freerouting.core.facade.HeadlessCheckpointListener;
import app.freerouting.core.facade.HeadlessRoutingCheckpoint;
import app.freerouting.core.facade.HeadlessRoutingProgressListener;
import app.freerouting.core.facade.HeadlessRoutingResult;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.FileFormat;
import app.freerouting.io.kicad.KiCadDrcReport;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

/**
 * Executes isolated {@code route} and {@code drc} daemon requests via {@link
 * HeadlessRoutingSession}.
 */
public final class DaemonJobRunner {

  private DaemonJobRunner() {}

  /** Executes a {@code route} request and streams progress, checkpoints, and final result. */
  public static void executeRoute(
      GlobalSettings globalSettings,
      String jobId,
      DaemonProtocol.RouteCommand cmd,
      CancellationToken.Controllable token,
      IpcChannel channel) {
    executeRoute(globalSettings, jobId, cmd, token, channel, null);
  }

  /**
   * Executes a {@code route} request with an optional callback invoked immediately before the
   * terminal result/error frame is written to {@code channel}.
   */
  public static void executeRoute(
      GlobalSettings globalSettings,
      String jobId,
      DaemonProtocol.RouteCommand cmd,
      CancellationToken.Controllable token,
      IpcChannel channel,
      Runnable onBeforeTerminalFrame) {
    RoutingJob routingJob = new RoutingJob(UUID.randomUUID());
    routingJob.startedAt = Instant.now();
    routingJob.pluginCommit = cmd.pluginCommit();
    routingJob.drcSettings =
        globalSettings != null
            ? globalSettings.drcSettings.clone()
            : new app.freerouting.settings.DesignRulesCheckerSettings();

    HeadlessRoutingSession session;
    try {
      session =
          buildSession(
              globalSettings,
              routingJob,
              cmd.design(),
              cmd.rules(),
              cmd.session(),
              cmd.kicadProject(),
              cmd.kicadDesignRules(),
              cmd.kicadBoard(),
              cmd.settings(),
              cmd.routingScope());
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      if (onBeforeTerminalFrame != null) {
        onBeforeTerminalFrame.run();
      }
      safeWrite(channel, DaemonProtocol.errorFrame(jobId, "SESSION_SETUP_FAILED", e.getMessage()));
      return;
    } catch (RuntimeException e) {
      if (!isPlacementNetworkError(e.getMessage())) {
        throw e;
      }
      if (onBeforeTerminalFrame != null) {
        onBeforeTerminalFrame.run();
      }
      writePlacementNetworkError(channel, jobId, e.getMessage());
      return;
    }

    boolean isKiCadInput =
        routingJob.input != null && routingJob.input.format == FileFormat.KICAD_DESIGN_JSON;

    HeadlessRoutingProgressListener progressListener = null;
    if (cmd.options().emitProgress()) {
      NdjsonProgressListener eventBuilder = new NdjsonProgressListener(routingJob, System.err);
      progressListener =
          progress -> {
            if (progress == null) {
              return;
            }
            NdjsonProgressListener.ProgressEvent event = eventBuilder.buildEvent(progress);
            safeWrite(channel, DaemonProtocol.progressFrame(jobId, event));
          };
    }

    HeadlessCheckpointListener checkpointListener = null;
    if (cmd.options().emitCheckpoints()) {
      String cpFmt = cmd.options().checkpointFormat();
      boolean wantKiCadCp = "kicad_json".equals(cpFmt) || ("auto".equals(cpFmt) && isKiCadInput);
      boolean wantSesCp = "ses".equals(cpFmt) || ("auto".equals(cpFmt) && !isKiCadInput);
      checkpointListener =
          new HeadlessCheckpointListener() {
            @Override
            public void onCheckpoint(HeadlessRoutingCheckpoint checkpoint) {
              if (checkpoint == null) {
                return;
              }
              safeWrite(
                  channel,
                  DaemonProtocol.checkpointFrame(
                      jobId, checkpoint, routingJob.routerSettings, cmd.options().encoding()));
            }

            @Override
            public boolean wantsSes() {
              return wantSesCp;
            }

            @Override
            public boolean wantsKiCadJson() {
              return wantKiCadCp;
            }
          };
    }

    String fmt = cmd.options().outputFormat();
    boolean computeSes =
        "ses".equals(fmt)
            || "fusion_scr".equals(fmt)
            || "both".equals(fmt)
            || ("auto".equals(fmt) && !isKiCadInput);

    HeadlessRoutingResult result =
        session.route(
            token, progressListener, checkpointListener, cmd.options().runDrc(), computeSes);
    routingJob.finishedAt = Instant.now();

    String cancelMode = null;
    if (token.isSoftCancelled()) {
      cancelMode = "soft";
    } else if (token.isCancelled()) {
      cancelMode = "hard";
    }

    if (onBeforeTerminalFrame != null) {
      onBeforeTerminalFrame.run();
    }
    if (isPlacementNetworkError(result.errorMessage())) {
      writePlacementNetworkError(channel, jobId, result.errorMessage());
      return;
    }
    safeWrite(
        channel,
        DaemonProtocol.routeResultFrame(
            jobId, routingJob, result, cancelMode, cmd.options(), cmd.design().name()));
  }

  private static final String PLACEMENT_NETWORK_ERROR = "Layout placement stopped: the ";

  private static boolean isPlacementNetworkError(String message) {
    return message != null
        && message.contains(PLACEMENT_NETWORK_ERROR)
        && message.contains(" network is switched on but cannot be used");
  }

  private static void writePlacementNetworkError(IpcChannel channel, String jobId, String message) {
    safeWrite(
        channel,
        DaemonProtocol.errorFrame(
            jobId,
            "PLACEMENT_NETWORK_FAILED",
            message.substring(message.indexOf(PLACEMENT_NETWORK_ERROR))));
  }

  /** Executes a {@code drc} request and writes the {@link KiCadDrcReport} result frame. */
  public static void executeDrc(
      GlobalSettings globalSettings,
      String jobId,
      DaemonProtocol.DrcCommand cmd,
      IpcChannel channel) {
    executeDrc(globalSettings, jobId, cmd, channel, null);
  }

  /**
   * Executes a {@code drc} request with an optional callback invoked immediately before the
   * terminal result/error frame is written to {@code channel}.
   */
  public static void executeDrc(
      GlobalSettings globalSettings,
      String jobId,
      DaemonProtocol.DrcCommand cmd,
      IpcChannel channel,
      Runnable onBeforeTerminalFrame) {
    long startMs = System.currentTimeMillis();
    RoutingJob drcJob = new RoutingJob(UUID.randomUUID());
    drcJob.drcSettings =
        globalSettings != null
            ? globalSettings.drcSettings.clone()
            : new app.freerouting.settings.DesignRulesCheckerSettings();

    HeadlessRoutingSession session;
    try {
      session =
          buildSession(
              globalSettings,
              drcJob,
              cmd.design(),
              cmd.rules(),
              cmd.session(),
              cmd.kicadProject(),
              cmd.kicadDesignRules(),
              cmd.kicadBoard(),
              cmd.settings(),
              null);
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      if (onBeforeTerminalFrame != null) {
        onBeforeTerminalFrame.run();
      }
      safeWrite(channel, DaemonProtocol.errorFrame(jobId, "SESSION_SETUP_FAILED", e.getMessage()));
      return;
    }

    DesignRulesChecker drcChecker = new DesignRulesChecker(session.board(), drcJob.drcSettings);
    KiCadDrcReport report = drcChecker.generateReport(cmd.design().name(), cmd.coordinateUnit());

    try {
      var routerSettings = session.routerSettings();
      var stats = session.board().getStatistics();
      report.qualityScore = (double) stats.getRouterScore(routerSettings);
      report.optimizerScore = (double) stats.getOptimizerScore(routerSettings);
    } catch (Exception e) {
      FRLogger.warn("Failed to calculate quality score for daemon DRC report: " + e.getMessage());
    }

    long elapsedMs = System.currentTimeMillis() - startMs;
    if (onBeforeTerminalFrame != null) {
      onBeforeTerminalFrame.run();
    }
    safeWrite(channel, DaemonProtocol.drcResultFrame(jobId, elapsedMs, report));
  }

  private static HeadlessRoutingSession buildSession(
      GlobalSettings globalSettings,
      RoutingJob routingJob,
      DaemonProtocol.BlobInput design,
      DaemonProtocol.BlobInput rules,
      DaemonProtocol.BlobInput session,
      DaemonProtocol.BlobInput kicadProject,
      DaemonProtocol.BlobInput kicadDesignRules,
      DaemonProtocol.BlobInput kicadBoard,
      app.freerouting.settings.RouterSettings overrideSettings,
      app.freerouting.core.facade.RoutingScope routingScope)
      throws HeadlessRoutingSession.SessionSetupException {
    SettingsMerger merger =
        globalSettings != null && globalSettings.settingsMergerProtype != null
            ? globalSettings.settingsMergerProtype.clone()
            : new SettingsMerger(new DefaultSettings());

    if (overrideSettings != null) {
      merger.addOrReplaceSources(new ApiSettings(overrideSettings));
    }

    HeadlessRoutingSession.Builder builder =
        HeadlessRoutingSession.builder()
            .routingJob(routingJob)
            .baseSettingsMerger(merger)
            .designBytes(design.bytes())
            .designName(design.name());

    if (rules != null) {
      builder.rulesBytes(rules.bytes()).rulesName(rules.name());
    }
    if (session != null) {
      builder.sessionBytes(session.bytes()).sessionName(session.name());
    }
    if (kicadProject != null) {
      builder.kicadProjectBytes(kicadProject.bytes()).kicadProjectName(kicadProject.name());
    }
    if (kicadDesignRules != null) {
      builder
          .kicadDesignRulesBytes(kicadDesignRules.bytes())
          .kicadDesignRulesName(kicadDesignRules.name());
    }
    if (kicadBoard != null) {
      builder.kicadBoardBytes(kicadBoard.bytes()).kicadBoardName(kicadBoard.name());
    }
    if (routingScope != null) {
      builder.routingScope(routingScope);
    }

    return builder.prepare();
  }

  static void safeWrite(IpcChannel channel, String line) {
    try {
      channel.writeLine(line);
    } catch (IOException e) {
      FRLogger.debug("Daemon IPC write failed (client likely disconnected): " + e.getMessage());
    }
  }
}
