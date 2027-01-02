package app.freerouting.core;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.events.RoutingJobLogEntryAddedEvent;
import app.freerouting.core.events.RoutingJobLogEntryAddedEventListener;
import app.freerouting.core.events.RoutingJobUpdatedEvent;
import app.freerouting.core.events.RoutingJobUpdatedEventListener;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.io.FileFormat;
import app.freerouting.io.kicad.KiCadBoardDrawings;
import app.freerouting.io.kicad.KiCadBoardStackup;
import app.freerouting.io.kicad.KiCadBoardZones;
import app.freerouting.io.kicad.KiCadCourtyards;
import app.freerouting.io.kicad.KiCadDesignRules;
import app.freerouting.io.kicad.KiCadFootprintLocks;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.RouterSettings;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Represents a job that needs to be processed by the router. */
public class RoutingJob implements Serializable, Comparable<RoutingJob> {

  public static final String DSN_FILE_EXTENSION = "dsn";
  public static final String BINARY_FILE_EXTENSION = "frb";
  private static final String RULES_FILE_EXTENSION = "rules";
  private static final String SES_FILE_EXTENSION = "ses";
  private static final String FUSION_SCRIPT_FILE_EXTENSION = "scr";

  @SerializedName("id")
  @Schema(name = "id", description = "Unique identifier for the routing job")
  public final UUID id = UUID.randomUUID();

  @SerializedName("created_at")
  @Schema(name = "created_at", description = "Job creation timestamp")
  public final Instant createdAt = Instant.now();

  // events to signal input and output updates
  protected final transient List<RoutingJobUpdatedEventListener> settingsUpdatedEventListeners =
      new ArrayList<>();
  protected final transient List<RoutingJobUpdatedEventListener> inputUpdatedEventListeners =
      new ArrayList<>();
  protected final transient List<RoutingJobUpdatedEventListener> outputUpdatedEventListeners =
      new ArrayList<>();
  protected final transient List<RoutingJobLogEntryAddedEventListener> logEntryAddedEventListeners =
      new ArrayList<>();

  @SerializedName("short_name")
  @Schema(name = "short_name", description = "A short name for the job")
  public String shortName = "N/A";

  @SerializedName("name")
  @Schema(description = "The name of the job")
  public String name;

  @SerializedName("started_at")
  @Schema(name = "started_at", description = "Job start timestamp")
  public Instant startedAt;

  @SerializedName("finished_at")
  @Schema(name = "finished_at", description = "Job completion timestamp")
  public Instant finishedAt;

  @SerializedName("state")
  @Schema(description = "The current state of the job")
  public volatile RoutingJobState state = RoutingJobState.INVALID;

  @SerializedName("stage")
  @Schema(description = "The current stage of the job")
  public RoutingStage stage = RoutingStage.IDLE;

  @SerializedName("priority")
  @Schema(description = "The priority of the job")
  public RoutingJobPriority priority = RoutingJobPriority.NORMAL;

  @SerializedName("session_id")
  @Schema(name = "session_id", description = "The session ID the job belongs to")
  public UUID sessionId;

  @SerializedName("user_id")
  @Schema(name = "user_id", description = "The user ID the job belongs to")
  public UUID userId;

  /**
   * Transient set of net numbers belonging to declared coupled differential pairs whose coupled
   * routing attempt failed and fell back to single-ended routing during this job.
   */
  public transient Set<Integer> coupledFallbackNets = Collections.synchronizedSet(new TreeSet<>());

  /**
   * Hashed API key used for internal telemetry attribution. Marked transient to avoid exposing in
   * API responses.
   */
  public transient String apiKeyHash;

  @SerializedName("input")
  @Schema(description = "Details of the uploaded input design file")
  public BoardFileDetails input;

  @SerializedName("output")
  @Schema(description = "Details of the routed output design file")
  public volatile BoardFileDetails output;

  @SerializedName("rules")
  @Schema(description = "Details of the uploaded design rules (.rules) file")
  public BoardFileDetails rules;

  /**
   * KiCad custom design rules (.kicad_dru), translated into clearance classes once the board is
   * loaded. Null if there are none.
   */
  public transient KiCadDesignRules kicadDesignRules;

  /**
   * The board settings of the KiCad project (.kicad_pro) given with the design, whose minimum track
   * width becomes the default neck width of the router. Null if there is none.
   */
  public transient KiCadProject kicadProject;

  /**
   * The physical stackup of the KiCad board (.kicad_pcb) given with the design, used to supply
   * exact copper-layer Z positions for via barrel lengths and dielectric data for impedance
   * solving. Null if there is none.
   */
  public transient KiCadBoardStackup kicadBoardStackup;

  /**
   * The zones of the KiCad board (.kicad_pcb) given with the design, whose clearance and minimum
   * width are applied to the planes once the board is loaded. Null if there is none.
   */
  public transient KiCadBoardZones kicadBoardZones;

  /**
   * The copper drawings without net of the same KiCad board, which the Specctra export leaves out:
   * they are inserted as obstacles once the board is loaded. Null if there is none.
   */
  public transient KiCadBoardDrawings kicadBoardDrawings;

  /** Whether {@link #kicadProject} was read from a {@code .kicad_pro} given by a client. */
  private transient boolean kicadProjectGiven;

  /**
   * The courtyards of the footprints of the same KiCad board, against which the courtyard functions
   * of the design rules are evaluated for the copper the router does not move. Null if there is
   * none.
   */
  public transient KiCadCourtyards kicadCourtyards;

  /**
   * Footprint lock state from the same {@code .kicad_pcb}. Null means the lock state is unknown.
   */
  public transient KiCadFootprintLocks kicadFootprintLocks;

  /**
   * Schematic page of each footprint. Live plugin JSON is preferred; otherwise the {@code
   * .kicad_pcb} is used. Null when neither source reported pages.
   */
  public transient KiCadFootprintPages kicadFootprintPages;

  /** Directory that holds the KiCad board and, when present, the schematic files. */
  public transient java.nio.file.Path kicadProjectDirectory;

  /** Plugin git commit sent with a daemon job. Null when the job was not started by the plugin. */
  public transient String pluginCommit;

  /**
   * Component poses at the moment KiCad courtyards were captured. Each value is {@code {x, y,
   * rotationDegrees}} in board units. Used to transform courtyards after placement.
   */
  public transient java.util.Map<String, double[]> layoutCourtyardOrigins;

  /**
   * RF can references whose courtyard a placed part may enter when it stays inside the can. Null
   * when can placement is off.
   */
  public transient java.util.Set<String> layoutAllowedCanOverlap;

  /** Counts and score curve of the last iterative layout placement. */
  public transient app.freerouting.autoroute.RfPlacementStats placementStats;

  @SerializedName("initial_session")
  @Schema(description = "Details of the initial session (.ses or .json) file to import")
  public BoardFileDetails initialSession;

  @SerializedName("host_cad")
  @Schema(name = "host_cad", description = "The CAD system that generated the board")
  public String hostCad;

  @SerializedName("host_version")
  @Schema(
      name = "host_version",
      description = "The version of the CAD system that generated the board")
  public String hostVersion;

  @SerializedName("drc")
  @Schema(description = "Details of the design rules check output")
  public BoardFileDetails drc;

  @SerializedName("router_settings")
  @Schema(name = "router_settings", description = "Router configuration settings")
  public RouterSettings routerSettings = new RouterSettings();

  @SerializedName("drc_settings")
  @Schema(name = "drc_settings", description = "DRC configuration settings")
  public DesignRulesCheckerSettings drcSettings = new DesignRulesCheckerSettings();

  @SerializedName("resource_usage")
  @Schema(name = "resource_usage", description = "Resource usage stats")
  public RouterJobResourceUsage resourceUsage = new RouterJobResourceUsage();

  public transient StoppableThread thread;
  public transient volatile RoutingBoard board;

  /** Per-stage before/after metrics retained for the result manifest. */
  public transient RoutingResultManifest.PhaseMetrics resultPhaseMetrics =
      new RoutingResultManifest.PhaseMetrics();

  public transient Instant timeoutAt;
  private boolean isCancelledByUser;

  /** Returns whether the user cancelled this job. */
  public boolean isCancelledByUser() {
    return isCancelledByUser;
  }

  /** Sets whether the user cancelled this job. */
  public void setCancelledByUser(boolean cancelledByUser) {
    isCancelledByUser = cancelledByUser;
  }

  @SerializedName("current_pass")
  @Schema(name = "current_pass", description = "Current routing pass")
  private int currentPass;

  /** We need a parameterless constructor for the serialization. */
  public RoutingJob() {
    this.name = "J-" + this.id.toString().substring(0, 6).toUpperCase();
    this.shortName = this.id.toString().substring(0, 6).toUpperCase();
  }

  /** Creates a new instance of DesignFile and prepares the intermediate file handling. */
  public RoutingJob(UUID sessionId) {
    this();
    this.sessionId = sessionId;
    this.shortName =
        this.sessionId.toString().substring(0, 6).toUpperCase()
            + "\\"
            + this.id.toString().substring(0, 6).toUpperCase();
  }

  /** Detects the file format from its binary content. */
  public static FileFormat getFileFormat(byte[] content) {
    if (content == null) {
      return FileFormat.UNKNOWN;
    }
    // First, check if it's a text-based format (JSON or SCR)
    int firstNonWs = -1;
    for (int i = 0; i < content.length; i++) {
      byte b = content[i];
      if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
        firstNonWs = i;
        break;
      }
    }
    if (firstNonWs >= 0) {
      if (content[firstNonWs] == '{') {
        return FileFormat.KICAD_DESIGN_JSON;
      }
      String textSample =
          new String(
                  content,
                  firstNonWs,
                  Math.min(content.length - firstNonWs, 64),
                  java.nio.charset.StandardCharsets.ISO_8859_1)
              .toUpperCase(java.util.Locale.ROOT);
      if (textSample.startsWith("GRID ")
          || textSample.startsWith("GRID;")
          || textSample.startsWith("SET ")
          || textSample.startsWith("LAYER ")
          || textSample.startsWith("WIRE ")
          || textSample.startsWith("CHANGE LAYER ")
          || textSample.startsWith("SCRIPT")
          || textSample.startsWith("RIPUP")) {
        return FileFormat.SCR;
      }
    }

    // Open the file as a binary file and read the first 6 bytes to determine the
    // file format
    try (InputStream fileInputStream = new ByteArrayInputStream(content)) {
      byte[] buffer = new byte[6];
      int bytesRead = fileInputStream.read(buffer, 0, 6);
      if (bytesRead == 6) {
        // Check if the file is a binary file
        if (buffer[0] == (byte) 0xAC
            && buffer[1] == (byte) 0xED
            && buffer[2] == (byte) 0x00
            && buffer[3] == (byte) 0x05) {
          return FileFormat.FRB;
        }

        // The signature follows all leading line breaks and blanks.
        java.util.Arrays.fill(buffer, (byte) 0);
        if (firstNonWs >= 0) {
          System.arraycopy(
              content, firstNonWs, buffer, 0, Math.min(6, content.length - firstNonWs));
        }

        // Check if the file is a DSN file (it starts with "(pcb" or "(PCB")
        if ((buffer[0] == (byte) 0x28
                && buffer[1] == (byte) 0x70
                && buffer[2] == (byte) 0x63
                && buffer[3] == (byte) 0x62)
            || (buffer[0] == (byte) 0x28
                && buffer[1] == (byte) 0x50
                && buffer[2] == (byte) 0x43
                && buffer[3] == (byte) 0x42)) {
          return FileFormat.DSN;
        }

        // Check if the file is a SES file (it starts with "(ses" or "(SES")
        if ((buffer[0] == (byte) 0x28
                && buffer[1] == (byte) 0x73
                && buffer[2] == (byte) 0x65
                && buffer[3] == (byte) 0x73)
            || (buffer[0] == (byte) 0x28
                && buffer[1] == (byte) 0x53
                && buffer[2] == (byte) 0x45
                && buffer[3] == (byte) 0x53)) {
          return FileFormat.SES;
        }

        // Check if the file is a RULES file (it starts with "(rules" or "(RULES")
        if (buffer[0] == (byte) 0x28
            && (buffer[1] == (byte) 0x72 || buffer[1] == (byte) 0x52)
            && (buffer[2] == (byte) 0x75 || buffer[2] == (byte) 0x55)
            && (buffer[3] == (byte) 0x6C || buffer[3] == (byte) 0x4C)) {
          return FileFormat.RULES;
        }
      }
    } catch (IOException _) {
      // Ignore the exception, it can happen with the built-in template or if the user
      // doesn't choose any file in the file dialog
    }

    return FileFormat.UNKNOWN;
  }

  /** Detects the file format from a file path extension. */
  public static FileFormat getFileFormat(Path path) {
    String filename = path.toString().toLowerCase();
    String[] parts = filename.split("\\.");
    if (parts.length > 1) {
      String extension = parts[parts.length - 1].toLowerCase();
      return switch (extension) {
        case DSN_FILE_EXTENSION -> FileFormat.DSN;
        case BINARY_FILE_EXTENSION -> FileFormat.FRB;
        case "ses" -> FileFormat.SES;
        case RULES_FILE_EXTENSION -> FileFormat.RULES;
        case "scr" -> FileFormat.SCR;
        case "json" -> FileFormat.KICAD_DESIGN_JSON;
        default -> FileFormat.UNKNOWN;
      };
    }

    return FileFormat.UNKNOWN;
  }

  /** Returns the current routing pass. */
  public int getCurrentPass() {
    return currentPass;
  }

  /** Sets the current routing pass. */
  public void setCurrentPass(int currentPass) {
    this.currentPass = currentPass;
  }

  /** Returns the elapsed job duration, or {@code null} before the job starts. */
  public Duration getDuration() {
    if (startedAt == null) {
      return null;
    }
    if (finishedAt != null) {
      return Duration.between(startedAt, finishedAt);
    }
    return Duration.between(startedAt, Instant.now());
  }

  /** Sets the input from file content. */
  public boolean setInput(byte[] inputFileContent) {
    this.input = new BoardFileDetails();
    this.input.addUpdatedEventListener(_ -> this.fireInputUpdatedEvent());
    return this.tryToSetInput(inputFileContent);
  }

  /** Loads the input file from the specified path. */
  public void setInput(String inputFilePath) throws IOException {
    setInput(new File(inputFilePath));
  }

  /** Loads the input file from the specified file. */
  public void setInput(File inputFile) throws IOException {
    setInputFromFile(inputFile);
  }

  /** Sets the rules from file content. */
  public boolean setRules(byte[] rulesFileContent) {
    this.rules = new BoardFileDetails();
    this.rules.format = FileFormat.RULES;
    this.rules.setData(rulesFileContent);
    return true;
  }

  /** Loads the rules file from the specified path. */
  public void setRules(String rulesFilePath) throws IOException {
    setRules(new File(rulesFilePath));
  }

  /** Loads the rules file from the specified file. */
  public void setRules(File rulesFile) throws IOException {
    if (rulesFile != null && rulesFile.exists()) {
      try (InputStream in = new FileInputStream(rulesFile)) {
        this.rules = new BoardFileDetails();
        this.rules.format = FileFormat.RULES;
        this.rules.setFilename(rulesFile.getName());
        this.rules.setData(in.readAllBytes());
      }
    }
  }

  /**
   * Forgets the KiCad files (design rules, project, board) read for the previous design of this
   * job, so that they are not applied to another design opened into it.
   */
  public void clearKiCadFiles() {
    this.kicadDesignRules = null;
    this.kicadProject = null;
    this.kicadBoardStackup = null;
    this.kicadBoardZones = null;
    this.kicadBoardDrawings = null;
    this.kicadCourtyards = null;
    this.kicadFootprintLocks = null;
    this.kicadFootprintPages = null;
    this.kicadProjectDirectory = null;
    this.layoutCourtyardOrigins = null;
    this.layoutAllowedCanOverlap = null;
  }

  /**
   * Reads the KiCad custom design rules of this job when explicitly provided.
   *
   * @param explicitFile the .kicad_dru given with the design, or null
   * @return false if {@code explicitFile} cannot be read
   */
  public boolean loadKiCadDesignRules(String explicitFile) {
    if (explicitFile == null) {
      return true;
    }
    Path path = Path.of(explicitFile);
    try {
      this.kicadDesignRules = KiCadDesignRules.read(path);
      FRLogger.info("Using the KiCad design rules of '" + path + "'.");
      return true;
    } catch (IOException | IllegalArgumentException e) {
      String reason = e instanceof NoSuchFileException ? "file not found" : e.getMessage();
      String message = "Couldn't read the KiCad design rules file '" + path + "': " + reason;
      FRLogger.error(message, null);
      return false;
    }
  }

  /**
   * Reads the KiCad project file of this job when explicitly provided.
   *
   * @param explicitFile the .kicad_pro given with the design, or null
   * @return false if {@code explicitFile} cannot be read
   */
  public boolean loadKiCadProject(String explicitFile) {
    if (explicitFile == null) {
      return true;
    }
    Path path = Path.of(explicitFile);
    try {
      this.kicadProject = KiCadProject.read(path);
      Double minWidth = this.kicadProject.minTrackWidthUm();
      Double minConnection = this.kicadProject.minConnectionWidthUm();
      FRLogger.info(
          "Using the KiCad project '"
              + path
              + "': "
              + (minWidth == null && minConnection == null
                  ? "it sets no minimum track or connection width."
                  : "minimum track width "
                      + (minWidth == null ? "not set" : minWidth + " um")
                      + ", minimum connection width "
                      + (minConnection == null ? "not set" : minConnection + " um")
                      + ": default neck width is "
                      + this.kicadProject.narrowestTraceWidthUm()
                      + " um (unless overridden)."));
      return true;
    } catch (IOException | IllegalArgumentException e) {
      String reason = e instanceof NoSuchFileException ? "file not found" : e.getMessage();
      FRLogger.error("Couldn't read the KiCad project file '" + path + "': " + reason, null);
      return false;
    }
  }

  /**
   * Reads the zones of the KiCad board file of this job when explicitly provided. Without a KiCad
   * project, the job checks the defaults of KiCad and the minimum track width of the board, if it
   * sets one, as KiCad does.
   *
   * @param explicitFile the .kicad_pcb given with the design, or null
   * @return false if {@code explicitFile} cannot be read
   */
  public boolean loadKiCadBoardZones(String explicitFile) {
    if (explicitFile == null) {
      return true;
    }
    Path path = Path.of(explicitFile);
    try {
      this.kicadBoardStackup = KiCadBoardStackup.read(path);
      this.kicadBoardZones = KiCadBoardZones.read(path);
      this.kicadBoardDrawings = KiCadBoardDrawings.read(path);
      this.kicadCourtyards = KiCadCourtyards.read(path);
      this.kicadFootprintLocks = KiCadFootprintLocks.read(path);
      this.kicadFootprintPages = KiCadFootprintPages.read(path);
      this.kicadProjectDirectory = path.toAbsolutePath().getParent();
      FRLogger.info(
          "Using the "
              + this.kicadBoardZones.zones().size()
              + " copper zones of the KiCad board '"
              + path
              + "'.");
      // Without a project file, KiCad checks the board against its default clearances and, on a
      // board of KiCad 5 or earlier, the minimum track width kept in the setup of the board.
      Double minWidth = this.kicadBoardZones.minTrackWidthUm();
      if (this.kicadProject == null) {
        this.kicadProject = KiCadProject.fromBoardSetup(path.getFileName().toString(), minWidth);
        FRLogger.info(
            "No KiCad project given: using the defaults of KiCad for the board '"
                + path
                + "' (copper to edge clearance "
                + this.kicadProject.copperEdgeClearanceUm()
                + " um, hole clearance "
                + this.kicadProject.holeClearanceUm()
                + " um)"
                + (minWidth == null
                    ? "."
                    : " and its minimum track width, "
                        + minWidth
                        + " um, as the default neck width")
                + " (unless overridden).");
      }
      return true;
    } catch (IOException | IllegalArgumentException e) {
      String reason = e instanceof NoSuchFileException ? "file not found" : e.getMessage();
      FRLogger.error("Couldn't read the KiCad board file '" + path + "': " + reason, null);
      return false;
    }
  }

  /**
   * Reads a KiCad file that a client gives with the design (API, MCP). The extension of {@code
   * filename} says which one, {@code .kicad_dru}, {@code .kicad_pro} or {@code .kicad_pcb}, as with
   * {@code -de}. The files can come in any order: a {@code .kicad_pro} always wins over the
   * defaults that a {@code .kicad_pcb} given without one implies.
   *
   * @param content the content of the file
   * @param filename the name of the file, whose extension says what it is
   * @throws IllegalArgumentException if the name is not one of these kinds, or the file is empty or
   *     cannot be read; the message says why
   */
  public void setKiCadFile(byte[] content, String filename) {
    String name = "";
    if (filename != null && !filename.isBlank()) {
      try {
        Path fileNamePath = Path.of(filename).getFileName();
        name = fileNamePath != null ? fileNamePath.toString() : "";
      } catch (java.nio.file.InvalidPathException e) {
        throw new IllegalArgumentException("'" + filename + "' is not a valid KiCad file name.", e);
      }
    }
    String lowerName = name.toLowerCase(Locale.ROOT);
    boolean isRules = lowerName.endsWith(".kicad_dru");
    boolean isProject = lowerName.endsWith(".kicad_pro");
    boolean isBoard = lowerName.endsWith(".kicad_pcb");
    if (!isRules && !isProject && !isBoard) {
      throw new IllegalArgumentException(
          "'"
              + name
              + "' is not a KiCad file that Freerouting reads: the file name must end with"
              + " .kicad_dru, .kicad_pro or .kicad_pcb");
    }
    if (content == null || content.length == 0) {
      throw new IllegalArgumentException("The KiCad file '" + name + "' is empty.");
    }
    String text = new String(content, StandardCharsets.UTF_8);
    try {
      if (isRules) {
        this.kicadDesignRules = KiCadDesignRules.parse(text, name);
        logInfo("Using the KiCad design rules of '" + name + "'.");
      } else if (isProject) {
        this.kicadProject = KiCadProject.parse(text, name);
        this.kicadProjectGiven = true;
        logInfo("Using the KiCad project '" + name + "'.");
      } else {
        KiCadBoardStackup stackup = KiCadBoardStackup.parse(text, name);
        KiCadBoardZones zones = KiCadBoardZones.parse(text, name);
        KiCadBoardDrawings drawings = KiCadBoardDrawings.parse(text, name);
        this.kicadBoardStackup = stackup;
        this.kicadBoardZones = zones;
        this.kicadBoardDrawings = drawings;
        this.kicadCourtyards = KiCadCourtyards.parse(text, name);
        this.kicadFootprintLocks = KiCadFootprintLocks.parse(text);
        this.kicadFootprintPages = KiCadFootprintPages.parse(text);
        try {
          Path named = Path.of(filename == null ? name : filename);
          if (named.getParent() != null) {
            this.kicadProjectDirectory = named.toAbsolutePath().getParent();
          }
        } catch (java.nio.file.InvalidPathException ignored) {
          // The sidecar name may be a bare file name.
        }
        logInfo(
            "Using the "
                + zones.zones().size()
                + " copper zones of the KiCad board '"
                + name
                + "'.");
        if (!this.kicadProjectGiven) {
          // Without a project file, KiCad checks the board against its defaults and the minimum
          // track width kept in the setup of the board, as loadKiCadBoardZones does.
          this.kicadProject = KiCadProject.fromBoardSetup(name, zones.minTrackWidthUm());
        }
      }
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "Couldn't read the KiCad file '" + name + "': " + e.getMessage(), e);
    }
  }

  /** Sets the initial session from file content. */
  public boolean setInitialSession(byte[] sessionFileContent, String filename) {
    this.initialSession = new BoardFileDetails();
    this.initialSession.setFilename(filename);
    this.initialSession.format = getFileFormat(sessionFileContent);
    if (this.initialSession.format == FileFormat.UNKNOWN && filename != null) {
      this.initialSession.format = getFileFormat(Path.of(filename));
    }
    this.initialSession.setData(sessionFileContent);
    return true;
  }

  /** Loads the initial session file from the specified file. */
  public void setInitialSession(File sessionFile) throws IOException {
    if (sessionFile != null && sessionFile.exists()) {
      try (InputStream in = new FileInputStream(sessionFile)) {
        setInitialSession(in.readAllBytes(), sessionFile.getName());
      }
    }
  }

  /** Returns the rules file associated with the output file. */
  public File getRulesFile() {
    return new File(changeFileExtension(this.output.getAbsolutePath(), RULES_FILE_EXTENSION));
  }

  /** Returns the Autodesk Fusion script file associated with the output file. */
  public File getFusionScriptFile() {
    return new File(
        changeFileExtension(this.output.getAbsolutePath(), FUSION_SCRIPT_FILE_EXTENSION));
  }

  /** Sets a placeholder input file for the specified path. */
  public void setDummyInputFile(String filename) {
    this.input = new BoardFileDetails();

    this.output = new BoardFileDetails();

    if ((filename != null) && (filename.toLowerCase().endsWith(DSN_FILE_EXTENSION))) {
      this.input.format = FileFormat.DSN;
      this.input.setFilename(filename);
    }
  }

  private boolean tryToSetInput(byte[] fileContent) {
    if (fileContent == null) {
      return false;
    }

    this.input.format = getFileFormat(fileContent);

    if (this.input.format != FileFormat.UNKNOWN) {
      this.input.setData(fileContent);
      fireInputUpdatedEvent();
      return true;
    }

    return false;
  }

  // Changes the file extension of the selected file
  private String changeFileExtension(String filename, String newFileExtension) {
    Path filePath = Path.of(filename);

    // Get the filename and split it into parts
    String originalFullPathWithoutFilename = filePath.getParent().toAbsolutePath().toString();
    String originalFilename = filePath.getFileName().toString();
    String[] nameParts = originalFilename.split("\\.");
    if (nameParts.length > 1) {
      String extension = nameParts[nameParts.length - 1].toLowerCase();
      if (extension.equals(newFileExtension)) {
        return filePath.toString();
      }
      String newFilename =
          originalFilename.substring(0, originalFilename.length() - extension.length() - 1)
              + "."
              + newFileExtension;

      return Path.of(originalFullPathWithoutFilename, newFilename).toString();
    }

    return Path.of(originalFullPathWithoutFilename, originalFilename + "." + newFileExtension)
        .toString();
  }

  /** Attempts to set the output file and returns whether its format is supported. */
  public boolean tryToSetOutputFile(File outputFile) {
    if (outputFile == null) {
      return false;
    }

    FileFormat ff = getFileFormat(outputFile.toPath());

    if ((ff == FileFormat.DSN)
        || (ff == FileFormat.FRB)
        || (ff == FileFormat.SES)
        || (ff == FileFormat.SCR)
        || (ff == FileFormat.KICAD_DESIGN_JSON)) {
      this.output = new BoardFileDetails(outputFile);
      this.output.addUpdatedEventListener(_ -> this.fireInputUpdatedEvent());
      this.output.format = ff == FileFormat.KICAD_DESIGN_JSON ? FileFormat.KICAD_SESSION_JSON : ff;
      fireOutputUpdatedEvent();
      return true;
    } else {
      return false;
    }
  }

  /** Returns the input file details as JSON. */
  public String getInputFileDetails() {
    return new BoardFileDetails(this.input.getFile()).toString();
  }

  /** Returns the output file details as JSON. */
  public String getOutputFileDetails() {
    return new BoardFileDetails(this.output.getFile()).toString();
  }

  @Override
  public int compareTo(RoutingJob o) {
    if (this.priority.ordinal() < o.priority.ordinal()) {
      return -1;
    } else if (this.priority.ordinal() > o.priority.ordinal()) {
      return 1;
    } else {
      return 0;
    }
  }

  /** Returns the input file details. */
  public BoardFileDetails getInput() {
    return input;
  }

  private void setInputFromFile(File inputFile) throws IOException {
    // Read the file contents into a byte array and initialize the RoutingJob object
    // with it
    byte[] content = Files.readAllBytes(inputFile.toPath());

    setInput(content);
    input.setFilename(inputFile.getAbsolutePath());
    if (input.format == FileFormat.UNKNOWN) {
      // As a fallback method, set the file format based on its extension
      input.format = getFileFormat(Path.of(input.getAbsolutePath()));
    }

    if (this.input.format == FileFormat.FRB) {
      this.output = new BoardFileDetails();
      this.output.addUpdatedEventListener(_ -> this.fireOutputUpdatedEvent());
      this.output.setFilename(changeFileExtension(input.getAbsolutePath(), BINARY_FILE_EXTENSION));
    }

    if (this.input.format == FileFormat.DSN) {
      this.output = new BoardFileDetails();
      this.output.addUpdatedEventListener(_ -> this.fireOutputUpdatedEvent());
      this.output.setFilename(changeFileExtension(input.getAbsolutePath(), SES_FILE_EXTENSION));
    }

    if (this.input.format == FileFormat.KICAD_DESIGN_JSON) {
      this.output = new BoardFileDetails();
      this.output.addUpdatedEventListener(_ -> this.fireOutputUpdatedEvent());
      this.output.setFilename(changeFileExtension(input.getAbsolutePath(), "json"));
    }

    if (this.input.format != FileFormat.UNKNOWN) {
      this.name = input.getFilenameWithoutExtension();
    }

    fireInputUpdatedEvent();
  }

  /** Applies the supplied router settings and returns whether any value changed. */
  public boolean setSettings(RouterSettings settings) {
    // Update the router settings that are defined in the settings parameter. All
    // other settings should remain the same.
    boolean wereSettingsChanged = this.routerSettings.applyNewValuesFrom(settings) > 0;
    fireSettingsUpdatedEvent();

    return wereSettingsChanged;
  }

  /** Registers a listener for settings updates. */
  public void addSettingsUpdatedEventListener(RoutingJobUpdatedEventListener listener) {
    settingsUpdatedEventListeners.add(listener);
  }

  /** Notifies listeners that settings changed. */
  public void fireSettingsUpdatedEvent() {
    RoutingJobUpdatedEvent event = new RoutingJobUpdatedEvent(this, this);
    for (RoutingJobUpdatedEventListener listener : settingsUpdatedEventListeners) {
      listener.onRoutingJobUpdated(event);
    }
  }

  /** Registers a listener for input updates. */
  public void addInputUpdatedEventListener(RoutingJobUpdatedEventListener listener) {
    inputUpdatedEventListeners.add(listener);
  }

  /** Notifies listeners that input changed. */
  public void fireInputUpdatedEvent() {
    RoutingJobUpdatedEvent event = new RoutingJobUpdatedEvent(this, this);
    for (RoutingJobUpdatedEventListener listener : inputUpdatedEventListeners) {
      listener.onRoutingJobUpdated(event);
    }
  }

  /** Registers a listener for output updates. */
  public void addOutputUpdatedEventListener(RoutingJobUpdatedEventListener listener) {
    outputUpdatedEventListeners.add(listener);
  }

  /** Notifies listeners that output changed. */
  public void fireOutputUpdatedEvent() {
    RoutingJobUpdatedEvent event = new RoutingJobUpdatedEvent(this, this);
    for (RoutingJobUpdatedEventListener listener : outputUpdatedEventListeners) {
      listener.onRoutingJobUpdated(event);
    }
  }

  /** Registers a listener for new log entries. */
  public void addLogEntryAddedEventListener(RoutingJobLogEntryAddedEventListener listener) {
    logEntryAddedEventListeners.add(listener);
  }

  /** Unregisters a listener for new log entries. */
  public void removeLogEntryAddedEventListener(RoutingJobLogEntryAddedEventListener listener) {
    logEntryAddedEventListeners.remove(listener);
  }

  /** Notifies listeners that a log entry was added. */
  public void fireLogEntryAddedEvent(LogEntry logEntry) {
    if (logEntry == null) {
      return;
    }
    RoutingJobLogEntryAddedEvent event = new RoutingJobLogEntryAddedEvent(this, this, logEntry);
    for (RoutingJobLogEntryAddedEventListener listener : logEntryAddedEventListeners) {
      listener.onLogEntryAdded(event);
    }
  }

  /** Adds an informational log entry for this job. */
  public void logInfo(String message) {
    LogEntry logEntry = FRLogger.info("[" + this.shortName + "] " + message, this.id);
    fireLogEntryAddedEvent(logEntry);
  }

  /** Adds a warning log entry for this job. */
  public void logWarning(String message) {
    LogEntry logEntry = FRLogger.warn("[" + this.shortName + "] " + message, this.id);
    fireLogEntryAddedEvent(logEntry);
  }

  /** Adds an error log entry for this job. */
  public void logError(String message, Throwable ex) {
    LogEntry logEntry = FRLogger.error("[" + this.shortName + "] " + message, this.id, ex);
    fireLogEntryAddedEvent(logEntry);
  }

  /** Adds a debug log entry for this job. */
  public void logDebug(String message) {
    LogEntry logEntry = FRLogger.debug("[" + this.shortName + "] " + message, this.id);
    fireLogEntryAddedEvent(logEntry);
  }

  /**
   * Resolves the detected host CAD name and version from parsed board communication if available.
   */
  public String getDetectedHost() {
    if (hostCad != null && !hostCad.isBlank()) {
      return (hostVersion != null && !hostVersion.isBlank())
          ? hostCad + "/" + hostVersion
          : hostCad;
    }
    if (board != null
        && board.communication != null
        && board.communication.specctraParserInfo != null) {
      String cad = board.communication.specctraParserInfo.hostCad;
      String ver = board.communication.specctraParserInfo.hostVersion;
      if (cad != null && !cad.isBlank()) {
        return (ver != null && !ver.isBlank()) ? cad + "/" + ver : cad;
      }
    }
    return null;
  }

  /**
   * Generates a compact JsonObject representation of this job for token-efficient LLM/API
   * responses.
   */
  public com.google.gson.JsonObject toCompactJsonObject() {
    com.google.gson.JsonObject json = new com.google.gson.JsonObject();
    json.addProperty("id", id.toString());
    if (sessionId != null) {
      json.addProperty("session_id", sessionId.toString());
    }
    json.addProperty("short_name", shortName);
    if (name != null) {
      json.addProperty("name", name);
    }
    json.addProperty("state", state != null ? state.name() : "UNKNOWN");
    json.addProperty("stage", stage != null ? stage.name() : "IDLE");
    json.addProperty("current_pass", currentPass);

    if (startedAt != null) {
      json.addProperty("started_at", startedAt.toString());
    }
    if (finishedAt != null) {
      json.addProperty("finished_at", finishedAt.toString());
    }
    var duration = getDuration();
    if (duration != null) {
      json.addProperty("duration_seconds", duration.toMillis() / 1000.0);
    }

    if (board != null) {
      var stats = board.getStatistics();
      if (stats != null) {
        com.google.gson.JsonObject statsObj = new com.google.gson.JsonObject();
        if (stats.nets != null) {
          statsObj.addProperty("total_nets", stats.nets.totalCount);
        }
        if (stats.connections != null) {
          statsObj.addProperty("unrouted_connections", stats.connections.incompleteCount);
        }
        if (stats.clearanceViolations != null) {
          statsObj.addProperty("clearance_violations", stats.clearanceViolations.totalCount);
        }
        if (routerSettings != null && routerSettings.scoring != null) {
          float score = stats.getRouterScore(routerSettings);
          statsObj.addProperty("normalized_score", score);
        }
        if (stats.unroutedNetFailures != null && !stats.unroutedNetFailures.isEmpty()) {
          statsObj.add(
              "unrouted_net_failures",
              app.freerouting.util.gson.GsonProvider.GSON.toJsonTree(stats.unroutedNetFailures));
        }
        json.add("statistics", statsObj);
      }
      java.util.List<app.freerouting.rules.RfRoutedSummary.NetSummary> rf =
          app.freerouting.rules.RfRoutedSummary.of(board, loadSurrogateModel());
      if (!rf.isEmpty()) {
        com.google.gson.JsonArray rfNets = new com.google.gson.JsonArray();
        for (app.freerouting.rules.RfRoutedSummary.NetSummary summary : rf) {
          com.google.gson.JsonObject entry = new com.google.gson.JsonObject();
          entry.addProperty("net_name", summary.netName());
          if (summary.narrowestRoutedWidthUm() != null) {
            entry.addProperty("narrowest_routed_width_um", summary.narrowestRoutedWidthUm());
          }
          com.google.gson.JsonArray layers = new com.google.gson.JsonArray();
          for (String layer : summary.layersUsed()) {
            layers.add(layer);
          }
          entry.add("layers_used", layers);
          entry.addProperty("via_count", summary.viaCount());
          if (summary.smallestDistanceToOtherNetsMm() != null) {
            entry.addProperty(
                "smallest_distance_to_other_nets_mm", summary.smallestDistanceToOtherNetsMm());
          }
          com.google.gson.JsonArray narrow = new com.google.gson.JsonArray();
          for (app.freerouting.rules.RfRoutedSummary.NarrowSegment segment :
              summary.narrowSegments()) {
            com.google.gson.JsonObject item = new com.google.gson.JsonObject();
            item.addProperty("layer", segment.layer());
            item.addProperty("length_mm", segment.lengthMm());
            item.addProperty("width_um", segment.widthUm());
            if (segment.impedanceOhm() != null) {
              item.addProperty("impedance_ohm", segment.impedanceOhm());
            }
            narrow.add(item);
          }
          entry.add("narrow_segments", narrow);
          if (summary.surrogateScore() != null) {
            entry.addProperty("surrogate_score", summary.surrogateScore());
          }
          if (summary.surrogateFrequencyMhz() != null) {
            entry.addProperty("surrogate_frequency_mhz", summary.surrogateFrequencyMhz());
          }
          if (summary.surrogateRefusal() != null) {
            entry.addProperty("surrogate_refusal", summary.surrogateRefusal());
          }
          rfNets.add(entry);
        }
        json.add("rf_nets", rfNets);
      }
    }

    if (resourceUsage != null) {
      com.google.gson.JsonObject resObj = new com.google.gson.JsonObject();
      resObj.addProperty("cpu_time_seconds", resourceUsage.cpuTimeUsed);
      resObj.addProperty("peak_memory_mb", resourceUsage.peakMemoryUsed);
      json.add("resource_usage", resObj);
    }

    return json;
  }

  /**
   * Loads the RF surrogate model named by {@code router.rf.surrogate_model}. Returns {@code null}
   * when the setting is absent. A damaged or unsupported file throws a clear error.
   */
  public app.freerouting.rules.RfSurrogateModel loadSurrogateModel() {
    if (routerSettings == null
        || routerSettings.rf == null
        || !routerSettings.rf.featuresEnabled()
        || routerSettings.rf.surrogateModel == null
        || routerSettings.rf.surrogateModel.isBlank()) {
      return null;
    }
    if (usesShortestChainScorer()) {
      return null;
    }
    if (surrogateModel == null) {
      surrogateModel =
          RfSurrogateModelLoader.load(java.nio.file.Path.of(routerSettings.rf.surrogateModel));
      app.freerouting.logger.FRLogger.info(
          "Loaded RF surrogate model "
              + surrogateModel.modelId()
              + " ("
              + surrogateModel.licence()
              + "). The score is an estimate for 100 MHz to 1.5 GHz and does not replace simulation"
              + " or measurement.");
    }
    return surrogateModel;
  }

  private transient app.freerouting.rules.RfSurrogateModel surrogateModel;

  /**
   * Loads the trained layout placement model named by {@code router.rf.layout_model}. Returns
   * {@code null} when the setting is absent. A damaged or missing directory throws a clear error.
   */
  public app.freerouting.rules.RfLayoutModel loadLayoutModel() {
    if (routerSettings == null
        || routerSettings.rf == null
        || !routerSettings.rf.featuresEnabled()
        || routerSettings.rf.layoutModel == null
        || routerSettings.rf.layoutModel.isBlank()) {
      return null;
    }
    if (layoutModel == null) {
      layoutModel = RfLayoutModelLoader.load(java.nio.file.Path.of(routerSettings.rf.layoutModel));
      app.freerouting.logger.FRLogger.info(
          "Loaded layout placement model from "
              + routerSettings.rf.layoutModel
              + ". Placement only; the model is never used for traces or copper.");
    }
    return layoutModel;
  }

  private transient app.freerouting.rules.RfLayoutModel layoutModel;

  /**
   * Original measured inputs of each RF chain, captured after optimization and before neural
   * routing. Used as the reference while neural routing scores candidates.
   */
  public transient java.util.Map<String, java.util.Map<String, Double>> rfOriginalChainInputs;

  /**
   * Copy of the loaded board before neural placement. Used to route the original placement when a
   * component was moved, so the end-of-job report can score against that original layout.
   */
  public transient app.freerouting.board.facade.RoutingBoard rfBoardBeforeNeuralPlacement;

  /**
   * Originals used by the end-of-job report. When neural placement moved a component, these inputs
   * come from routing the original placement. Otherwise they are the inputs captured after
   * optimization.
   */
  public transient java.util.Map<String, java.util.Map<String, Double>>
      rfEndReportOriginalChainInputs;

  /**
   * When {@code true}, the pipeline is routing the original placement only to measure the original
   * layout for the end-of-job report. Neural placement and neural routing stay off for that pass.
   */
  public transient boolean rfCapturingReportOriginals;

  /**
   * Originals used by the end-of-job report. The finished layout is scored against the original
   * layout, not against itself.
   */
  public java.util.Map<String, java.util.Map<String, Double>> rfReportOriginalChainInputs() {
    if (rfEndReportOriginalChainInputs != null && !rfEndReportOriginalChainInputs.isEmpty()) {
      return rfEndReportOriginalChainInputs;
    }
    return rfOriginalChainInputs;
  }

  /** Returns {@code true} when the job uses the built-in shortest-chain test scorer. */
  public boolean usesShortestChainScorer() {
    return routerSettings != null
        && routerSettings.rf != null
        && routerSettings.rf.featuresEnabled()
        && "shortest_chain".equals(routerSettings.rf.surrogateModel);
  }
}
