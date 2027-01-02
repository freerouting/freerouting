package app.freerouting.core.facade;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.PadPlaneConnection;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.core.BoardFileDetails;
import app.freerouting.core.BoardSettingsApplier;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.ClearanceBaseline;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.FileFormat;
import app.freerouting.io.kicad.KiCadBoardDrawings;
import app.freerouting.io.kicad.KiCadBoardStackup;
import app.freerouting.io.kicad.KiCadBoardZones;
import app.freerouting.io.kicad.KiCadCourtyards;
import app.freerouting.io.kicad.KiCadDesignRules;
import app.freerouting.io.kicad.KiCadDesignRulesTranslator;
import app.freerouting.io.kicad.KiCadFootprintLocks;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.io.kicad.KiCadJsonReader;
import app.freerouting.io.kicad.KiCadNetlessCopper;
import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.io.kicad.KiCadRuleAreaImporter;
import app.freerouting.io.specctra.DsnReadOptions;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.RulesReader;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPairDetector;
import app.freerouting.rules.Net;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.DsnFileSettings;
import app.freerouting.settings.sources.KiCadProjectSettings;
import app.freerouting.settings.sources.RulesFileSettings;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified, stream-capable, zero-disk session loader for headless routing.
 *
 * <p>Consolidates board parsing (Specctra DSN or KiCad JSON), {@link SettingsMerger} precedence
 * resolution, optional {@code .rules} application, optional KiCad sidecar handling ({@code
 * .kicad_pro}, {@code .kicad_dru}, {@code .kicad_pcb}), board connectivity preparation, and
 * optional initial session import ({@code .ses} or KiCad JSON) into a single shared setup path used
 * by both {@link FreeroutingHeadlessEngine} and the batch CLI runner.
 */
public final class HeadlessRoutingSession {

  private final RoutingJob routingJob;
  private final RoutingBoard board;
  private final RouterSettings routerSettings;

  private HeadlessRoutingSession(
      RoutingJob routingJob, RoutingBoard board, RouterSettings routerSettings) {
    this.routingJob = routingJob;
    this.board = board;
    this.routerSettings = routerSettings;
  }

  /** Returns the prepared {@link RoutingJob} backing this session. */
  public RoutingJob routingJob() {
    return routingJob;
  }

  /** Returns the loaded and configured {@link RoutingBoard}. */
  public RoutingBoard board() {
    return board;
  }

  /** Returns the merged {@link RouterSettings} resolved for this session. */
  public RouterSettings routerSettings() {
    return routerSettings;
  }

  /**
   * Executes routing on this prepared session synchronously on the calling thread.
   *
   * @param cancellationToken cooperative cancellation token (defaults to {@link
   *     CancellationToken#none()} if null)
   * @param progressListener optional progress callback listener
   * @param runDrc whether to run authoritative DRC after routing
   * @param computeSes whether to serialize the routed board to Specctra SES bytes
   * @return routing result
   */
  public HeadlessRoutingResult route(
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      boolean runDrc,
      boolean computeSes) {
    return route(cancellationToken, progressListener, null, runDrc, computeSes);
  }

  /**
   * Executes routing on this prepared session synchronously on the calling thread with an optional
   * checkpoint callback.
   *
   * @param cancellationToken cooperative cancellation token (defaults to {@link
   *     CancellationToken#none()} if null)
   * @param progressListener optional progress callback listener
   * @param checkpointListener optional checkpoint listener invoked on pass improvements
   * @param runDrc whether to run authoritative DRC after routing
   * @param computeSes whether to serialize the routed board to Specctra SES bytes
   * @return routing result
   */
  public HeadlessRoutingResult route(
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      HeadlessCheckpointListener checkpointListener,
      boolean runDrc,
      boolean computeSes) {
    return FreeroutingHeadlessEngine.route(
        routingJob, cancellationToken, progressListener, checkpointListener, runDrc, computeSes);
  }

  /** Creates a new builder for {@link HeadlessRoutingSession}. */
  public static Builder builder() {
    return new Builder();
  }

  /** Exception thrown when session inputs cannot be parsed or applied cleanly. */
  public static final class SessionSetupException extends Exception {
    public SessionSetupException(String message) {
      super(message);
    }

    public SessionSetupException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /** Fluent, stream-capable builder for {@link HeadlessRoutingSession}. */
  public static final class Builder {
    private RoutingJob routingJob;
    private byte[] designBytes;
    private String designName = "design.dsn";
    private byte[] rulesBytes;
    private String rulesName;
    private byte[] sessionBytes;
    private String sessionName;
    private byte[] kicadProjectBytes;
    private String kicadProjectName;
    private byte[] kicadDesignRulesBytes;
    private String kicadDesignRulesName;
    private byte[] kicadBoardBytes;
    private String kicadBoardName;
    private SettingsMerger baseSettingsMerger;
    private RouterSettings settings;
    private RoutingScope routingScope;

    /** Sets an existing {@link RoutingJob} to populate instead of allocating a fresh one. */
    public Builder routingJob(RoutingJob routingJob) {
      this.routingJob = routingJob;
      return this;
    }

    /** Sets the primary design (DSN or KiCad JSON) as raw bytes. */
    public Builder designBytes(byte[] designBytes) {
      this.designBytes = designBytes != null ? designBytes.clone() : null;
      return this;
    }

    /** Sets the primary design (DSN or KiCad JSON) from a UTF-8 string. */
    public Builder designContent(String designContent) {
      if (designContent != null) {
        this.designBytes = designContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the primary design (DSN or KiCad JSON) from an input stream. */
    public Builder designStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.designBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the design name hint used in session headers, format detection, and logs. */
    public Builder designName(String designName) {
      if (designName != null && !designName.isBlank()) {
        this.designName = designName;
      }
      return this;
    }

    /** Sets the optional {@code .rules} file content as raw bytes. */
    public Builder rulesBytes(byte[] rulesBytes) {
      this.rulesBytes = rulesBytes != null ? rulesBytes.clone() : null;
      return this;
    }

    /** Sets the optional {@code .rules} file content from a UTF-8 string. */
    public Builder rulesContent(String rulesContent) {
      if (rulesContent != null) {
        this.rulesBytes = rulesContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional {@code .rules} file content from an input stream. */
    public Builder rulesStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.rulesBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename hint of the optional {@code .rules} file. */
    public Builder rulesName(String rulesName) {
      this.rulesName = rulesName;
      return this;
    }

    /** Sets the optional initial session ({@code .ses} or KiCad JSON) as raw bytes. */
    public Builder sessionBytes(byte[] sessionBytes) {
      this.sessionBytes = sessionBytes != null ? sessionBytes.clone() : null;
      return this;
    }

    /** Sets the optional initial session from a UTF-8 string. */
    public Builder sessionContent(String sessionContent) {
      if (sessionContent != null) {
        this.sessionBytes = sessionContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional initial session from an input stream. */
    public Builder sessionStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.sessionBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename hint of the optional initial session. */
    public Builder sessionName(String sessionName) {
      this.sessionName = sessionName;
      return this;
    }

    /** Sets the optional KiCad project ({@code .kicad_pro}) content as raw bytes. */
    public Builder kicadProjectBytes(byte[] kicadProjectBytes) {
      this.kicadProjectBytes = kicadProjectBytes != null ? kicadProjectBytes.clone() : null;
      return this;
    }

    /** Sets the optional KiCad project ({@code .kicad_pro}) content from a UTF-8 string. */
    public Builder kicadProjectContent(String kicadProjectContent) {
      if (kicadProjectContent != null) {
        this.kicadProjectBytes = kicadProjectContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional KiCad project ({@code .kicad_pro}) content from an input stream. */
    public Builder kicadProjectStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadProjectBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename hint of the optional KiCad project ({@code .kicad_pro}) file. */
    public Builder kicadProjectName(String kicadProjectName) {
      this.kicadProjectName = kicadProjectName;
      return this;
    }

    /** Sets the optional KiCad custom design rules ({@code .kicad_dru}) content as raw bytes. */
    public Builder kicadDesignRulesBytes(byte[] kicadDesignRulesBytes) {
      this.kicadDesignRulesBytes =
          kicadDesignRulesBytes != null ? kicadDesignRulesBytes.clone() : null;
      return this;
    }

    /**
     * Sets the optional KiCad custom design rules ({@code .kicad_dru}) content from a UTF-8 string.
     */
    public Builder kicadDesignRulesContent(String kicadDesignRulesContent) {
      if (kicadDesignRulesContent != null) {
        this.kicadDesignRulesBytes = kicadDesignRulesContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /**
     * Reads the optional KiCad custom design rules ({@code .kicad_dru}) content from an input
     * stream.
     */
    public Builder kicadDesignRulesStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadDesignRulesBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename hint of the optional KiCad custom design rules ({@code .kicad_dru}). */
    public Builder kicadDesignRulesName(String kicadDesignRulesName) {
      this.kicadDesignRulesName = kicadDesignRulesName;
      return this;
    }

    /** Sets the optional KiCad board ({@code .kicad_pcb}) content as raw bytes. */
    public Builder kicadBoardBytes(byte[] kicadBoardBytes) {
      this.kicadBoardBytes = kicadBoardBytes != null ? kicadBoardBytes.clone() : null;
      return this;
    }

    /** Sets the optional KiCad board ({@code .kicad_pcb}) content from a UTF-8 string. */
    public Builder kicadBoardContent(String kicadBoardContent) {
      if (kicadBoardContent != null) {
        this.kicadBoardBytes = kicadBoardContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional KiCad board ({@code .kicad_pcb}) content from an input stream. */
    public Builder kicadBoardStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadBoardBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename hint of the optional KiCad board ({@code .kicad_pcb}) file. */
    public Builder kicadBoardName(String kicadBoardName) {
      this.kicadBoardName = kicadBoardName;
      return this;
    }

    /**
     * Sets an optional base {@link SettingsMerger} prototype (e.g. containing CLI, JSON file, or
     * environment sources). It is cloned before design/sidecar sources are added.
     */
    public Builder baseSettingsMerger(SettingsMerger baseSettingsMerger) {
      this.baseSettingsMerger = baseSettingsMerger;
      return this;
    }

    /** Sets highest-priority {@link RouterSettings} overrides (applied as {@link ApiSettings}). */
    public Builder settings(RouterSettings settings) {
      this.settings = settings != null ? settings.clone() : null;
      return this;
    }

    /** Sets an optional {@link RoutingScope} restricting routing to a subset of nets/components. */
    public Builder routingScope(RoutingScope routingScope) {
      this.routingScope = routingScope;
      return this;
    }

    /**
     * Parses all provided streams/bytes, merges settings, constructs and configures the {@link
     * RoutingBoard}, and returns a ready-to-route {@link HeadlessRoutingSession}.
     *
     * @return prepared routing session
     * @throws SessionSetupException if any input fails to parse or apply
     */
    public HeadlessRoutingSession prepare() throws SessionSetupException {
      if (designBytes == null || designBytes.length == 0) {
        throw new SessionSetupException("Primary design input must not be null or empty");
      }

      RoutingJob job = this.routingJob != null ? this.routingJob : new RoutingJob();
      if (this.routingJob == null || job.name == null || job.name.isBlank()) {
        job.name = designName;
      }

      // 1. Parse optional KiCad sidecars (in-memory, zero disk)
      parseKiCadSidecars(job);

      // 2. Resolve settings using SettingsMerger priority ladder
      boolean isJsonDesign = isJsonContent(designBytes, designName);
      if (job.input == null) {
        job.input = new BoardFileDetails();
        job.input.setFilename(designName);
        job.input.format = isJsonDesign ? FileFormat.KICAD_DESIGN_JSON : FileFormat.DSN;
      } else if (job.input.format == null || job.input.format == FileFormat.UNKNOWN) {
        job.input.format = isJsonDesign ? FileFormat.KICAD_DESIGN_JSON : FileFormat.DSN;
      }
      SettingsMerger settingsMerger =
          baseSettingsMerger != null
              ? baseSettingsMerger.clone()
              : new SettingsMerger(new DefaultSettings());

      if (!isJsonDesign) {
        settingsMerger.addOrReplaceSources(
            new DsnFileSettings(new ByteArrayInputStream(designBytes), designName));
      }
      if (job.kicadProject != null) {
        settingsMerger.addOrReplaceSources(new KiCadProjectSettings(job.kicadProject));
      }
      if (rulesBytes != null && rulesBytes.length > 0) {
        String effectiveRulesName = rulesName != null ? rulesName : "rules.rules";
        settingsMerger.addOrReplaceSources(
            new RulesFileSettings(new ByteArrayInputStream(rulesBytes), effectiveRulesName));
      }
      if (settings != null) {
        settingsMerger.addOrReplaceSources(new ApiSettings(settings));
      }

      RouterSettings routerSettings = settingsMerger.merge();
      job.routerSettings = routerSettings;

      // 3. Parse primary design (DSN or KiCad JSON) into RoutingBoard
      DsnReadOptions importOptions = DsnReadOptions.forSettings(routerSettings);
      BoardReadResult readResult;
      if (isJsonDesign) {
        try (Reader reader =
            new InputStreamReader(new ByteArrayInputStream(designBytes), StandardCharsets.UTF_8)) {
          readResult = KiCadJsonReader.readBoard(reader, null, new ItemIdGenerator());
        } catch (Exception e) {
          throw new SessionSetupException("JSON IO error: " + e.getMessage(), e);
        }
        KiCadFootprintLocks jsonLocks = KiCadFootprintLocks.fromJson(designBytes);
        if (jsonLocks != null) {
          job.kicadFootprintLocks = jsonLocks;
        }
        KiCadFootprintPages jsonPages = KiCadFootprintPages.fromJson(designBytes);
        if (jsonPages != null) {
          job.kicadFootprintPages = KiCadFootprintPages.merge(jsonPages, job.kicadFootprintPages);
        }
      } else {
        readResult =
            DsnReader.readBoard(
                designBytes, null, new ItemIdGenerator(), designName, importOptions);
      }

      RoutingBoard board = extractBoard(readResult);
      String duplicateLayers = board.layerStructure.duplicateSignalLayerError();
      if (duplicateLayers != null) {
        throw new SessionSetupException(duplicateLayers);
      }
      String duplicatePlanes = board.layerStructure.duplicatePlaneLayerWarning();
      if (duplicatePlanes != null) {
        FRLogger.warn(duplicatePlanes);
      }
      job.board = board;

      // 4. Apply board-level rules, KiCad sidecars, and settings overrides
      int boardLayerCount = board.getLayerCount();
      if (routerSettings.getLayerCount() != boardLayerCount) {
        routerSettings.setLayerCount(boardLayerCount);
      }

      if (rulesBytes != null && rulesBytes.length > 0) {
        String effectiveRulesName = rulesName != null ? rulesName : "rules.rules";
        boolean rulesApplied =
            RulesReader.read(new ByteArrayInputStream(rulesBytes), effectiveRulesName, board);
        if (!rulesApplied) {
          throw new SessionSetupException(
              "Failed to apply rules file '" + effectiveRulesName + "' to board");
        }
      }

      routerSettings.applyBoardSpecificOptimizations(board);
      routerSettings.applyNetClassExclusions(board);
      applyKiCadSidecarsToBoard(job, board);
      BoardSettingsApplier settingsApplier = new BoardSettingsApplier();
      settingsApplier.applyAll(board, job);
      prepareBoardConnectivity(board, routerSettings, isJsonDesign);
      // Pair detection runs after the first settings apply.
      settingsApplier.applyRfNetSettings(board, job);

      // 5. Optional initial session (SES or KiCad JSON) import
      if (sessionBytes != null && sessionBytes.length > 0) {
        try {
          boolean isJsonSession = isJsonContent(sessionBytes, sessionName);
          if (isJsonSession) {
            FRLogger.info("Importing KiCad JSON session data onto board");
            try (Reader r =
                new InputStreamReader(
                    new ByteArrayInputStream(sessionBytes), StandardCharsets.UTF_8)) {
              KiCadJsonReader.importSession(r, board);
            }
          } else {
            FRLogger.info("Importing Specctra SES session data onto board");
            SesReader.read(new ByteArrayInputStream(sessionBytes), board);
          }
        } catch (Exception e) {
          FRLogger.error("Failed to import session data onto board", e);
          throw new SessionSetupException("Failed to import session data: " + e.getMessage(), e);
        }
      }

      // 6. Optional granular routing scope (exclude unscoped nets, lock unscoped traces/vias)
      if (routingScope != null && !routingScope.isUnrestricted()) {
        applyRoutingScope(board, routingScope);
      }

      captureInitialClearanceBaseline(board);
      return new HeadlessRoutingSession(job, board, routerSettings);
    }

    private void parseKiCadSidecars(RoutingJob job) throws SessionSetupException {
      if (kicadDesignRulesBytes != null && kicadDesignRulesBytes.length > 0) {
        String sourceName =
            kicadDesignRulesName != null ? kicadDesignRulesName : "design.kicad_dru";
        try {
          String text = new String(kicadDesignRulesBytes, StandardCharsets.UTF_8);
          job.kicadDesignRules = KiCadDesignRules.parse(text, sourceName);
          FRLogger.info("Using the KiCad design rules of '" + sourceName + "'.");
        } catch (Exception e) {
          throw new SessionSetupException(
              "Couldn't read the KiCad design rules '" + sourceName + "': " + e.getMessage(), e);
        }
      }

      if (kicadProjectBytes != null && kicadProjectBytes.length > 0) {
        String sourceName = kicadProjectName != null ? kicadProjectName : "design.kicad_pro";
        try {
          String text = new String(kicadProjectBytes, StandardCharsets.UTF_8);
          job.kicadProject = KiCadProject.parse(text, sourceName);
          FRLogger.info("Using the KiCad project '" + sourceName + "'.");
        } catch (Exception e) {
          throw new SessionSetupException(
              "Couldn't read the KiCad project '" + sourceName + "': " + e.getMessage(), e);
        }
      }

      if (kicadBoardBytes != null && kicadBoardBytes.length > 0) {
        String sourceName = kicadBoardName != null ? kicadBoardName : "design.kicad_pcb";
        try {
          String text = new String(kicadBoardBytes, StandardCharsets.UTF_8);
          job.kicadBoardStackup = KiCadBoardStackup.parse(text, sourceName);
          job.kicadBoardZones = KiCadBoardZones.parse(text, sourceName);
          job.kicadBoardDrawings = KiCadBoardDrawings.parse(text, sourceName);
          job.kicadCourtyards = KiCadCourtyards.parse(text, sourceName);
          if (job.kicadFootprintLocks == null) {
            job.kicadFootprintLocks = KiCadFootprintLocks.parse(text);
          }
          job.kicadFootprintPages =
              KiCadFootprintPages.merge(job.kicadFootprintPages, KiCadFootprintPages.parse(text));
          if (job.kicadProjectDirectory == null && kicadBoardName != null) {
            try {
              java.nio.file.Path named = java.nio.file.Path.of(kicadBoardName);
              if (named.getParent() != null) {
                job.kicadProjectDirectory = named.toAbsolutePath().getParent();
              }
            } catch (java.nio.file.InvalidPathException ignored) {
              // The sidecar name may be a bare file name.
            }
          }
          FRLogger.info(
              "Using the "
                  + job.kicadBoardZones.zones().size()
                  + " copper zones of the KiCad board '"
                  + sourceName
                  + "'.");
          if (job.kicadProject == null) {
            job.kicadProject =
                KiCadProject.fromBoardSetup(sourceName, job.kicadBoardZones.minTrackWidthUm());
          }
        } catch (Exception e) {
          throw new SessionSetupException(
              "Couldn't read the KiCad board '" + sourceName + "': " + e.getMessage(), e);
        }
      }
    }
  }

  private static RoutingBoard extractBoard(BoardReadResult readResult)
      throws SessionSetupException {
    RoutingBoard board;
    if (readResult instanceof BoardReadResult.Success s) {
      board = (RoutingBoard) s.board();
    } else if (readResult instanceof BoardReadResult.OutlineMissing o) {
      board = (RoutingBoard) o.board();
    } else if (readResult instanceof BoardReadResult.ParseError p) {
      throw new SessionSetupException(
          "Design parse error at '" + p.location() + "': " + p.detail());
    } else if (readResult instanceof BoardReadResult.IoError io) {
      throw new SessionSetupException("Design IO error: " + io.cause().getMessage(), io.cause());
    } else {
      throw new SessionSetupException("Unknown design board read result");
    }
    if (board == null) {
      throw new SessionSetupException("Design did not contain a valid board");
    }
    return board;
  }

  private static void applyKiCadSidecarsToBoard(RoutingJob job, RoutingBoard board) {
    if (job.kicadDesignRules != null) {
      KiCadDesignRulesTranslator.Result result =
          KiCadDesignRulesTranslator.apply(
              board,
              job.kicadDesignRules,
              job.kicadCourtyards,
              job.kicadBoardZones == null ? null : job.kicadBoardZones.layerNames());
      for (String warning : result.warnings()) {
        job.logWarning("KiCad design rules: " + warning);
      }
      job.logInfo(KiCadDesignRulesTranslator.summary(result, job.kicadDesignRules.sourceName()));
    }

    if (job.kicadProject != null && job.kicadProject.narrowestTraceWidthUm() != null) {
      double minWidth =
          board.communication.physicalToBoard(job.kicadProject.narrowestTraceWidthUm(), Unit.UM);
      int minHalfWidth = (int) Math.ceil(minWidth / 2);
      if (minHalfWidth > board.rules.getMinAllowedTraceHalfWidth()) {
        board.rules.setMinAllowedTraceHalfWidth(minHalfWidth);
        job.logInfo(
            "KiCad project: no automatic narrowing below the minimum track or connection width of "
                + job.kicadProject.narrowestTraceWidthUm()
                + " um.");
      }
    }

    if (job.kicadBoardStackup != null && job.kicadBoardStackup.isPresent()) {
      String[] boardLayerNames = new String[board.getLayerCount()];
      for (int i = 0; i < boardLayerNames.length; i++) {
        boardLayerNames[i] =
            board.layerStructure.layers[i] != null ? board.layerStructure.layers[i].name : "";
      }
      int applied =
          board.layerStructure.applyLayerZPositions(
              job.kicadBoardStackup.layerZPositionsForBoard(boardLayerNames));
      if (applied > 0) {
        job.logInfo(
            "KiCad board '"
                + job.kicadBoardStackup.sourceName()
                + "': applied stackup Z positions to "
                + applied
                + " layer(s).");
      }
      if (board.rules != null) {
        board.rules.setPhysicalStackup(
            job.kicadBoardStackup.toPhysicalStackupForBoard(boardLayerNames));
      }
    }

    if (job.kicadBoardZones != null) {
      applyKiCadZoneFillRules(job, board, job.kicadBoardZones);
      if (FeatureFlagsSettings.isIsolationRulesEnabled()
          && !job.kicadBoardZones.ruleAreas().isEmpty()) {
        KiCadRuleAreaImporter.Result result =
            KiCadRuleAreaImporter.insert(board, job.kicadBoardZones);
        job.logInfo(
            "KiCad board '"
                + job.kicadBoardZones.sourceName()
                + "': inserted "
                + result.ruleAreas()
                + " rule area(s) ("
                + result.wireAreas()
                + " wire, "
                + result.viaAreas()
                + " via, "
                + result.componentAreas()
                + " component obstacle(s)"
                + (result.skipped() > 0 ? "; " + result.skipped() + " skipped" : "")
                + ").");
      }
    }

    if (job.kicadBoardDrawings != null && !job.kicadBoardDrawings.netlessCopper().isEmpty()) {
      KiCadNetlessCopper.Result result = KiCadNetlessCopper.insert(board, job.kicadBoardDrawings);
      job.logInfo(
          "KiCad board '"
              + job.kicadBoardDrawings.sourceName()
              + "': "
              + result.drawings()
              + " copper drawings and text characters without net inserted as "
              + result.areas()
              + " obstacles.");
    }
  }

  private static void applyKiCadZoneFillRules(
      RoutingJob job, RoutingBoard board, KiCadBoardZones boardZones) {
    Communication communication = board.communication;
    int matched = 0;
    List<ConductionArea> areas = new ArrayList<>(board.getConductionAreas());
    areas.sort(Comparator.comparingInt(Item::getId));
    for (ConductionArea area : areas) {
      if (area.netCount() != 1 || board.rules.nets.get(area.getNetNumber(0)) == null) {
        continue;
      }
      String netName = board.rules.nets.get(area.getNetNumber(0)).name;
      String layerName = board.layerStructure.layers[area.getLayer()].name;
      double[] box = communication.coordinateTransform.boardToDsn(area.boundingBox());
      for (int i = 0; i < box.length; i++) {
        box[i] = Unit.scale(box[i], communication.unit, Unit.UM);
      }
      KiCadBoardZones.Zone best = null;
      double bestDistance = Double.MAX_VALUE;
      for (KiCadBoardZones.Zone zone : boardZones.zones()) {
        if (!zone.netName().equals(netName) || !zone.isOnLayer(layerName)) {
          continue;
        }
        double distance =
            Math.abs(zone.minXUm() - box[0])
                + Math.abs(-zone.maxYUm() - box[1])
                + Math.abs(zone.maxXUm() - box[2])
                + Math.abs(-zone.minYUm() - box[3]);
        if (distance < bestDistance) {
          bestDistance = distance;
          best = zone;
        }
      }
      if (best == null) {
        continue;
      }
      matched++;
      int clearance = (int) Math.ceil(communication.physicalToBoard(best.clearanceUm(), Unit.UM));
      int minWidth = (int) Math.ceil(communication.physicalToBoard(best.minThicknessUm(), Unit.UM));
      if (clearance != area.getFillClearance() || minWidth != area.getFillMinWidth()) {
        area.setFillRules(clearance, minWidth);
      }
      PadPlaneConnection.Mode padConnection =
          PadPlaneConnection.Mode.valueOf(best.padConnection().name());
      int thermalGap =
          (int) Math.round(communication.physicalToBoard(best.thermalGapUm(), Unit.UM));
      int spokeWidth =
          (int) Math.round(communication.physicalToBoard(best.thermalBridgeWidthUm(), Unit.UM));
      if (padConnection != area.getPadConnection()
          || thermalGap != area.getThermalGap()
          || spokeWidth != area.getThermalSpokeWidth()) {
        area.setPadConnectionRules(padConnection, thermalGap, spokeWidth);
      }
      double edgeClearanceUm =
          job.kicadProject != null
              ? job.kicadProject.copperEdgeClearanceUm()
              : boardZones.edgeClearanceUm();
      int edgeClearance = (int) Math.round(communication.physicalToBoard(edgeClearanceUm, Unit.UM));
      if (edgeClearance != area.getFillEdgeClearance()) {
        area.setFillEdgeClearance(edgeClearance);
      }
      boolean fillets = best.cornerSmoothing() == KiCadBoardZones.CornerSmoothing.FILLET;
      int corner =
          best.cornerSmoothing() == KiCadBoardZones.CornerSmoothing.NONE
              ? 0
              : (int) Math.round(communication.physicalToBoard(best.cornerRadiusUm(), Unit.UM));
      if (fillets != area.hasCornerFillets() || corner != area.getCornerSmoothing()) {
        area.setFillCornerSmoothing(fillets, corner);
      }
    }
    int matchedPads = applyKiCadPadConnections(board, boardZones);
    job.logInfo(
        "KiCad board '"
            + boardZones.sourceName()
            + "': zone clearance and minimum width applied to "
            + matched
            + " of "
            + areas.size()
            + " planes, pad connection to "
            + matchedPads
            + " pads.");
  }

  private static int applyKiCadPadConnections(RoutingBoard board, KiCadBoardZones boardZones) {
    Communication communication = board.communication;
    double cell = 10.0;
    Map<Long, List<KiCadBoardZones.Pad>> padsByCell = new HashMap<>();
    for (KiCadBoardZones.Pad pad : boardZones.pads()) {
      long key = cellKey(Math.round(pad.xUm() / cell), Math.round(-pad.yUm() / cell));
      padsByCell.computeIfAbsent(key, _ -> new ArrayList<>()).add(pad);
    }
    int matched = 0;
    List<Pin> pins = new ArrayList<>(board.getPins());
    pins.sort(Comparator.comparingInt(Item::getId));
    for (Pin pin : pins) {
      double[] centre = communication.coordinateTransform.boardToDsn(pin.getCenter().toFloat());
      double x = Unit.scale(centre[0], communication.unit, Unit.UM);
      double y = Unit.scale(centre[1], communication.unit, Unit.UM);
      String firstLayer = board.layerStructure.layers[pin.firstLayer()].name;
      String lastLayer = board.layerStructure.layers[pin.lastLayer()].name;
      KiCadBoardZones.Pad best = null;
      double bestDistance = 5.0;
      long cellX = Math.round(x / cell);
      long cellY = Math.round(y / cell);
      for (long dx = -1; dx <= 1; dx++) {
        for (long dy = -1; dy <= 1; dy++) {
          List<KiCadBoardZones.Pad> candidates = padsByCell.get(cellKey(cellX + dx, cellY + dy));
          if (candidates == null) {
            continue;
          }
          for (KiCadBoardZones.Pad pad : candidates) {
            double distance = Math.hypot(pad.xUm() - x, -pad.yUm() - y);
            if (distance < bestDistance
                && (pad.isOnLayer(firstLayer) || pad.isOnLayer(lastLayer))) {
              bestDistance = distance;
              best = pad;
            }
          }
        }
      }
      if (best == null) {
        continue;
      }
      matched++;
      FloatPoint shapeCentre =
          communication.coordinateTransform.dsnToBoard(
              new double[] {
                Unit.scale(best.shapeXUm(), Unit.UM, communication.unit),
                Unit.scale(-best.shapeYUm(), Unit.UM, communication.unit)
              });
      pin.setPlaneConnection(
          new PadPlaneConnection(
              PadPlaneConnection.Mode.valueOf(best.connection().name()),
              best.throughHole(),
              shapeCentre.x,
              shapeCentre.y,
              communication.physicalToBoard(best.sizeXUm() / 2.0, Unit.UM),
              communication.physicalToBoard(best.sizeYUm() / 2.0, Unit.UM),
              best.angleDeg(),
              best.spokeAngleDeg(),
              best.circular(),
              (int) Math.round(communication.physicalToBoard(best.thermalGapUm(), Unit.UM)),
              (int)
                  Math.round(communication.physicalToBoard(best.thermalBridgeWidthUm(), Unit.UM))));
    }
    return matched;
  }

  private static long cellKey(long x, long y) {
    return (x << 32) ^ (y & 0xFFFFFFFFL);
  }

  private static boolean isJsonContent(byte[] data, String filename) {
    if (filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".json")) {
      return true;
    }
    if (data != null) {
      for (byte b : data) {
        if (!Character.isWhitespace((char) b)) {
          return b == '{';
        }
      }
    }
    return false;
  }

  private static void prepareBoardConnectivity(
      RoutingBoard board, RouterSettings routerSettings, boolean isKicadJson) {
    if (board == null) {
      return;
    }
    board.expandBoundingBoxToIncludeAllItems();
    board.reduceNetsOfRouteItems();
    boolean fixKicadFootprints =
        routerSettings != null && Boolean.TRUE.equals(routerSettings.fixKicadFootprints);
    board.connectNetlessPads(isKicadJson, fixKicadFootprints, new int[1]);
    board.clusterNetTies();
    DifferentialPairDetector.detectAndRegister(board.rules);
  }

  static void applyRoutingScope(RoutingBoard board, RoutingScope scope) {
    if (board == null || board.rules == null || scope == null || scope.isUnrestricted()) {
      return;
    }
    Set<Integer> scopedNetNumbers = new HashSet<>();

    if (!scope.includeNetNames().isEmpty()) {
      for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
        Net net = board.rules.nets.get(i);
        if (net != null && scope.includeNetNames().contains(net.name)) {
          scopedNetNumbers.add(net.netNumber);
        }
      }
    }

    if (!scope.includeComponentRefs().isEmpty() && board.components != null) {
      Set<Integer> scopedComponentIds = new HashSet<>();
      for (int i = 1; i <= board.components.count(); i++) {
        Component component = board.components.get(i);
        if (component != null && scope.includeComponentRefs().contains(component.name)) {
          scopedComponentIds.add(component.id);
        }
      }
      if (!scopedComponentIds.isEmpty()) {
        for (Pin pin : board.getPins()) {
          if (scopedComponentIds.contains(pin.getComponentId())) {
            for (int netNo : pin.netNumbers) {
              if (netNo > 0) {
                scopedNetNumbers.add(netNo);
              }
            }
          }
        }
      }
    }

    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net net = board.rules.nets.get(i);
      if (net != null && !scopedNetNumbers.contains(net.netNumber)) {
        net.setIgnoredByAutorouter(true);
      }
    }

    if (scope.lockUnscopedTraces()) {
      for (Item item : board.getItems()) {
        if ((item instanceof Trace || item instanceof Via) && item.netCount() > 0) {
          boolean allNetsInScope = true;
          for (int netNo : item.netNumbers) {
            if (!scopedNetNumbers.contains(netNo)) {
              allNetsInScope = false;
              break;
            }
          }
          if (!allNetsInScope && !item.isUserFixed()) {
            item.setFixedState(FixedState.USER_FIXED);
          }
        }
      }
    }
  }

  static void captureInitialClearanceBaseline(RoutingBoard board) {
    if (board == null) {
      return;
    }
    Collection<ClearanceViolation> initialViolations =
        new DesignRulesChecker(board, null).getAllClearanceViolations();
    board.preExistingClearanceViolationsCount = initialViolations.size();
    int unfixable = 0;
    for (ClearanceViolation v : initialViolations) {
      if (v.isUnfixable()) {
        unfixable++;
      }
    }
    board.unfixableClearanceViolationsCount = unfixable;
    board.clearanceBaseline = new ClearanceBaseline(initialViolations);
  }
}
