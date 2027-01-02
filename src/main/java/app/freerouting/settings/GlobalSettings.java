package app.freerouting.settings;

import static app.freerouting.constants.Constants.FREEROUTING_VERSION;

import app.freerouting.autoroute.BoardUpdateStrategy;
import app.freerouting.autoroute.ItemSelectionStrategy;
import app.freerouting.core.BoardFileDetails;
import app.freerouting.io.FileFormat;
import app.freerouting.io.kicad.KiCadAdjacentFiles;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.ReflectionUtil;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import java.io.IOException;
import java.io.Serializable;
import java.io.Writer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Aggregates persisted, runtime, and source-specific Freerouting settings. */
public class GlobalSettings implements Serializable {

  private static Path userDataPath = AppPaths.getDefaultUserDataPath();
  private static Path configurationFilePath = userDataPath.resolve("freerouting.json");
  private static Boolean isUserDataPathLocked = false;
  private static volatile GlobalSettings currentInstance;

  /**
   * Returns the currently active GlobalSettings instance.
   *
   * <p>Checks {@code Freerouting.globalSettings} first if available in JVM runtime, then falls back
   * to {@code currentInstance}.
   */
  public static GlobalSettings current() {
    GlobalSettings fromFreerouting = getFreeroutingGlobalSettingsIfAvailable();
    if (fromFreerouting != null) {
      return fromFreerouting;
    }
    return currentInstance;
  }

  // Resolved once, in a holder class so that the JIT treats the getter as a constant: every
  // clearance lookup asks whether granular tracing is on, which reads the settings, and
  // Field.get repeats its access check on each read.
  private static final class FreeroutingGlobalSettingsGetter {
    static final MethodHandle GETTER = resolve();

    private static MethodHandle resolve() {
      try {
        Class<?> freeroutingClass =
            Class.forName(
                "app.freerouting.Freerouting", false, GlobalSettings.class.getClassLoader());
        return MethodHandles.publicLookup()
            .findStaticGetter(freeroutingClass, "globalSettings", GlobalSettings.class);
      } catch (Throwable _) {
        // Ignored in environments where Freerouting is not loaded or unavailable
        return null;
      }
    }
  }

  private static GlobalSettings getFreeroutingGlobalSettingsIfAvailable() {
    MethodHandle getter = FreeroutingGlobalSettingsGetter.GETTER;
    if (getter == null) {
      return null;
    }
    try {
      return (GlobalSettings) getter.invokeExact();
    } catch (Throwable _) {
      // Ignored in environments where Freerouting is not loaded or unavailable
      return null;
    }
  }

  /** Sets the currently active GlobalSettings instance. */
  public static void setCurrent(GlobalSettings settings) {
    currentInstance = settings;
  }

  public final transient RuntimeEnvironment runtimeEnvironment = new RuntimeEnvironment();

  @SerializedName("version")
  public String version;

  @SerializedName("profile")
  public final UserProfileSettings userProfileSettings = new UserProfileSettings();

  /**
   * Legacy router settings bridge retained for JSON serialization and compatibility.
   *
   * @deprecated Use {@link #settingsMergerProtype} to obtain merged {@link RouterSettings}. This
   *     field is retained as a serialisation bridge for {@code freerouting.json} (written on save,
   *     read back on load) and as a target for legacy code paths such as {@code
   *     applyCommandLineArguments} and {@code setValue}. The {@code @SerializedName} is also
   *     required so that {@code ReflectionUtil.setFieldValue} can resolve the {@code "router.*"}
   *     property path. Do not use this field to drive routing decisions — obtain a merged {@link
   *     RouterSettings} via {@link #settingsMergerProtype} instead.
   */
  @Deprecated
  @SerializedName("router")
  public final RouterSettings routerSettings = new RouterSettings();

  @SerializedName("drc")
  public final DesignRulesCheckerSettings drcSettings = new DesignRulesCheckerSettings();

  @SerializedName("gui")
  public final GuiApplicationSettings guiSettings = new GuiApplicationSettings();

  @SerializedName("plugin")
  public final PluginSettings pluginSettings = new PluginSettings();

  @SerializedName("api_server")
  public final ApiServerSettings apiServerSettings = new ApiServerSettings();

  @SerializedName("mcp_server")
  public final McpServerSettings mcpServerSettings = new McpServerSettings();

  @SerializedName("network")
  public final NetworkSettings networkSettings = new NetworkSettings();

  @SerializedName("logging")
  public final LoggingSettings logging = new LoggingSettings();

  @SerializedName("feature_flags")
  public final FeatureFlagsSettings featureFlags = new FeatureFlagsSettings();

  @SerializedName("usage_and_diagnostic_data")
  public final UsageAndDiagnosticDataSettings usageAndDiagnosticData =
      new UsageAndDiagnosticDataSettings();

  @SerializedName("statistics")
  public final StatisticsSettings statistics = new StatisticsSettings();

  @SerializedName("debug")
  public final transient DebugSettings debugSettings = new DebugSettings();

  @SerializedName("cli")
  public final transient CliApplicationSettings cliSettings = new CliApplicationSettings();

  private final transient String[] supportedLanguages = {
    "en", "de", "zh", "zh_TW", "hi", "es", "it", "fr", "ar", "bn", "ru", "pt", "pt_BR", "ja", "ko",
    "pl", "nl", "tr", "vi", "id", "uk", "cs", "hu", "th", "sv", "ro", "ca", "da", "el", "fi", "he",
    "hr", "lt", "nb", "sk", "sl"
  };

  public transient boolean showHelpOption;
  public transient String compareFile1;
  public transient String compareFile2;
  // DRC report file details that we got from the command line arguments.
  public transient BoardFileDetails drcReportFile;

  /**
   * The initial input file path provided via command line arguments. This is used for
   * initialization and then transferred to RoutingJob.
   */
  public transient String initialInputFile;

  /**
   * The initial output file path provided via command line arguments. This is used for
   * initialization and then transferred to RoutingJob.
   */
  public transient String initialOutputFile;

  /**
   * Additional output file paths provided via command line arguments (-do file1+file2 or -do file1
   * -do file2).
   */
  public transient java.util.List<String> additionalOutputFiles = new java.util.ArrayList<>();

  /**
   * The initial rules file path provided via command line arguments. This is used for
   * initialization.
   */
  public transient String initialRulesFile;

  /**
   * The KiCad custom design rules file (.kicad_dru) provided with the design file via the -de
   * command line argument.
   */
  public transient String initialKiCadDesignRulesFile;

  /**
   * The KiCad project file (.kicad_pro) provided with the design file via the -de command line
   * argument. The larger of its minimum track width and minimum connection width becomes the
   * default {@code router.neck_width_um}.
   */
  public transient String initialKiCadProjectFile;

  /**
   * The KiCad board file (.kicad_pcb) provided with the design file via the -de command line
   * argument. Null if there is none. The fill settings of its zones, which the DSN does not carry,
   * are applied to the planes of the design.
   */
  public transient String initialKiCadBoardFile;

  /**
   * Handles the KiCad files named like the DSN design that lie next to it without having been given
   * with the -de command line argument: with {@code feature_flags.load_adjacent_files} they are
   * loaded as if they had been given ({@link #loadAdjacentKiCadFiles()}), otherwise a warning names
   * them ({@link #warnAboutAdjacentKiCadFiles()}).
   */
  public void loadOrWarnAboutAdjacentKiCadFiles() {
    if (featureFlags.loadAdjacentFiles) {
      loadAdjacentKiCadFiles();
    } else {
      warnAboutAdjacentKiCadFiles();
    }
  }

  /**
   * Takes the KiCad files named like the DSN design and lying next to it ({@code
   * <boardname>.kicad_pro}, {@code .kicad_dru}, {@code .kicad_pcb}) as if they had been given with
   * the -de command line argument, for each kind that was not given. A file given with -de is never
   * replaced. The log names every file taken this way.
   *
   * @return the files taken, empty if there are none
   */
  public List<Path> loadAdjacentKiCadFiles() {
    List<Path> adjacent =
        KiCadAdjacentFiles.notGiven(
            initialInputFile,
            initialKiCadDesignRulesFile,
            initialKiCadProjectFile,
            initialKiCadBoardFile);
    for (Path file : adjacent) {
      String name = file.toString();
      if (name.endsWith(".kicad_pro")) {
        initialKiCadProjectFile = name;
      } else if (name.endsWith(".kicad_dru")) {
        initialKiCadDesignRulesFile = name;
      } else {
        initialKiCadBoardFile = name;
      }
      FRLogger.info("Loading '" + file + "', found next to the design and not given with -de.");
    }
    return adjacent;
  }

  /**
   * Warns when KiCad files named like the DSN design ({@code <boardname>.kicad_pro}, {@code
   * .kicad_dru}, {@code .kicad_pcb}) lie next to it without having been given with the -de command
   * line argument. They are not loaded: the inputs stay those given with -de. The warning prints
   * the -de argument that would load them, and the feature flag that loads them automatically.
   *
   * @return the -de argument that also loads the adjacent files, or null if there are none
   */
  public String warnAboutAdjacentKiCadFiles() {
    List<Path> adjacent =
        KiCadAdjacentFiles.notGiven(
            initialInputFile,
            initialKiCadDesignRulesFile,
            initialKiCadProjectFile,
            initialKiCadBoardFile);
    if (adjacent.isEmpty()) {
      return null;
    }
    String project = initialKiCadProjectFile;
    String designRules = initialKiCadDesignRulesFile;
    String board = initialKiCadBoardFile;
    List<String> names = new ArrayList<>();
    for (Path file : adjacent) {
      String name = file.toString();
      names.add("'" + file.getFileName() + "'");
      if (name.endsWith(".kicad_pro")) {
        project = name;
      } else if (name.endsWith(".kicad_dru")) {
        designRules = name;
      } else {
        board = name;
      }
    }
    List<String> files =
        Stream.of(
                initialInputFile,
                designSessionFilename,
                initialRulesFile,
                project,
                designRules,
                board)
            .filter(Objects::nonNull)
            .toList();
    boolean hasPlus = files.stream().anyMatch(f -> f.indexOf('+') >= 0);
    String argument;
    if (hasPlus) {
      argument =
          files.stream()
              .map(f -> f.chars().anyMatch(Character::isWhitespace) ? "\"" + f + "\"" : f)
              .collect(Collectors.joining(" "));
    } else {
      argument = String.join("+", files);
      if (argument.chars().anyMatch(Character::isWhitespace)) {
        argument = "\"" + argument + "\"";
      }
    }
    FRLogger.warn(
        String.join(", ", names)
            + (names.size() == 1 ? " lies" : " lie")
            + " next to the design but "
            + (names.size() == 1 ? "is" : "are")
            + " not loaded, because these KiCad files are only read when given with -de. The KiCad"
            + " DRC checks the rules that the DSN file does not carry (minimum track width, custom"
            + " rules, zone fills), so the routed board may fail it. To use them, run with: -de "
            + argument
            + " (or add --feature_flags.load_adjacent_files=true to load the files next to the"
            + " design automatically)");
    return argument;
  }

  /**
   * The designSessionFilename field stores the optional Specctra session file (.ses) path provided
   * via the -de command line argument.
   */
  public transient String designSessionFilename;

  /** Exit code from the most recent headless CLI routing run (for harness consumption). */
  public transient int cliExitCode = 0;

  /** If true, recalculates benchmark scores from a benchmark JSON file and exits. */
  public transient boolean calculateBenchmarkScores = false;

  /** Input benchmark JSON file for score calculation. */
  public transient String benchmarkScoresInput;

  /** Output JSON file for recalculated benchmark scores. */
  public transient String benchmarkScoresOutput;

  /**
   * The current locale for the application. It is initialized based on the system default locale,
   * but can be overridden via command line arguments.
   */
  public transient Locale currentLocale = Locale.getDefault();

  /**
   * Prototype instance of SettingsMerger for merging settings from various sources. These sources
   * are loaded at startup, and they are not going to change during runtime. The other settings
   * sources (like settings from DNS, SES or RULES files, or set by the user on the GUI or via the
   * API) are handled separately in combination with this.
   */
  public transient SettingsMerger settingsMergerProtype;

  /** Creates global settings with the supported system locale and default source merger. */
  public GlobalSettings() {
    // validate and set the current locale
    boolean isSupported =
        Arrays.stream(supportedLanguages)
            .anyMatch(
                lang ->
                    lang.equalsIgnoreCase(currentLocale.getLanguage())
                        || lang.equalsIgnoreCase(currentLocale.toString())
                        || lang.equalsIgnoreCase(currentLocale.toLanguageTag().replace("-", "_")));
    if (!isSupported) {
      // the fallback language is English
      currentLocale = Locale.ENGLISH;
    }

    settingsMergerProtype = new SettingsMerger(new DefaultSettings());
  }

  /** Prevents subsequent calls from changing the user-data path. */
  public static void lockUserDataPath() {
    isUserDataPathLocked = true;
  }

  /** Returns the directory used for persistent user settings. */
  public static Path getUserDataPath() {
    return userDataPath;
  }

  /**
   * Sets the persistent user-data directory unless the path has already been locked.
   *
   * @param userDataPath directory to use for persistent settings
   */
  public static void setUserDataPath(Path userDataPath) {
    if (!isUserDataPathLocked) {
      GlobalSettings.userDataPath = userDataPath;
      GlobalSettings.configurationFilePath = userDataPath.resolve("freerouting.json");
    }
  }

  /**
   * Returns the resolved absolute path of the {@code freerouting.json} configuration file.
   *
   * <p>This path is derived from {@link #getUserDataPath()} and is updated atomically whenever
   * {@link #setUserDataPath(Path)} is called (before the lock is engaged). Use this accessor for
   * logging, diagnostics, or tests that need to verify where the configuration file is written.
   */
  public static Path getConfigurationFilePath() {
    return configurationFilePath;
  }

  /**
   * Resets the user-data-path lock and path to their initial defaults.
   *
   * <p><strong>For testing only.</strong> Must never be called from production code. Resets both
   * static path fields and the lock flag so that {@link #setUserDataPath(Path)} can be exercised in
   * isolated unit tests.
   */
  public static void resetForTesting() {
    isUserDataPathLocked = false;
    userDataPath = AppPaths.getDefaultUserDataPath();
    configurationFilePath = userDataPath.resolve("freerouting.json");
    currentInstance = null;
  }

  /**
   * Returns the "release-safe" version string to be written to {@code freerouting.json}.
   *
   * <p>The {@code -SNAPSHOT} suffix (appended by the build system to development builds) is
   * stripped so that only real release versions are recorded in the config file.
   *
   * <p>This matters for migration: we only want to trigger per-version migration steps when the
   * user updates from one <em>release</em> to another, not on every SNAPSHOT rebuild. Concretely,
   * both {@code "2.2.1-SNAPSHOT"} and {@code "2.2.1"} produce {@code "2.2.1"}.
   *
   * @return the normalized version string, with any {@code -SNAPSHOT} suffix removed
   */
  public static String getReleaseSafeVersion() {
    String v = FREEROUTING_VERSION;
    int snapshotIdx = v.indexOf("-SNAPSHOT");
    return snapshotIdx >= 0 ? v.substring(0, snapshotIdx) : v;
  }

  /**
   * Compares two release-style version strings (e.g. {@code "2.2.0"} vs {@code "2.3.1"}).
   *
   * @return negative if {@code v1 < v2}, zero if equal, positive if {@code v1 > v2}. Returns {@code
   *     -1}/{@code +1} without further detail when either string cannot be parsed as a
   *     dot-separated numeric version.
   */
  static int compareVersionStrings(String v1, String v2) {
    if (v1 == null && v2 == null) {
      return 0;
    }
    if (v1 == null) {
      return -1;
    }
    if (v2 == null) {
      return 1;
    }
    String[] parts1 = v1.split("\\.");
    String[] parts2 = v2.split("\\.");
    int len = Math.max(parts1.length, parts2.length);
    for (int i = 0; i < len; i++) {
      try {
        int n1 = i < parts1.length ? Integer.parseInt(parts1[i]) : 0;
        int n2 = i < parts2.length ? Integer.parseInt(parts2[i]) : 0;
        if (n1 != n2) {
          return Integer.compare(n1, n2);
        }
      } catch (NumberFormatException e) {
        String s1 = i < parts1.length ? parts1[i] : "";
        String s2 = i < parts2.length ? parts2[i] : "";
        int cmp = s1.compareTo(s2);
        if (cmp != 0) {
          return cmp;
        }
      }
    }
    return 0;
  }

  /**
   * Loads settings from the default JSON settings file.
   *
   * <p>Throws {@link NoSuchFileException} when the file (or its parent directory) does not exist
   * yet — this is the expected first-run condition and callers should treat it as "create a new
   * default config".
   *
   * <p>Throws {@link AccessDeniedException} when the OS denies read access to the file or its
   * parent directory. The exception message already contains the path; the caller should log an
   * actionable warning that includes instructions on how to fix permissions.
   *
   * <p>Returns {@code null} when the file exists but its JSON content is corrupt or cannot be
   * parsed. A WARN message is logged internally before returning so the user is always notified
   * regardless of how the caller handles the return value.
   */
  public static GlobalSettings load() throws IOException {
    return loadWithMigration(true, null);
  }

  /**
   * Loads settings from {@code freerouting.json}, optionally deferring version-migration writes.
   *
   * @param saveOnVersionChange whether to immediately re-save when {@code version} differs
   * @param outSaveNeeded optional flag set to {@code true} when {@code version} differed
   * @return loaded and migrated {@link GlobalSettings}, or {@code null} if corrupt
   * @throws IOException if reading fails
   */
  public static GlobalSettings loadWithMigration(
      boolean saveOnVersionChange, AtomicBoolean outSaveNeeded) throws IOException {
    if (!Files.exists(configurationFilePath)
        && userDataPath.equals(AppPaths.getDefaultUserDataPath())) {
      AppPaths.migrateLegacyDirectory(AppPaths.getLegacyTempDirectory(), userDataPath);
    }
    GlobalSettings loadedSettings = null;
    JsonObject rawJson = null;
    try {
      String jsonContent = Files.readString(configurationFilePath, StandardCharsets.UTF_8);
      JsonElement parsed = JsonParser.parseString(jsonContent);
      if (parsed != null && parsed.isJsonObject()) {
        rawJson = parsed.getAsJsonObject();
      }
      loadedSettings = GsonProvider.GSON.fromJson(jsonContent, GlobalSettings.class);
    } catch (com.google.gson.JsonSyntaxException | com.google.gson.JsonIOException e) {
      // The file exists but is corrupt or cannot be parsed — log an actionable WARN
      // and fall through with loadedSettings == null so the caller starts fresh.
      FRLogger.warn(
          "freerouting.json at '"
              + configurationFilePath
              + "' is corrupt or cannot be parsed — starting with default settings. "
              + "Delete the file or fix its JSON content manually to suppress this message. "
              + "Parse error: "
              + e.getMessage());
      return null;
    }
    // NoSuchFileException and AccessDeniedException (both extend IOException) propagate
    // to the caller as-is.  The caller is responsible for logging actionable messages.

    GlobalSettings defaultSettings = new GlobalSettings();
    if (loadedSettings != null) {
      // Preserve the version that was stored in the file so that future migration
      // code can compare it against the current release version.
      // NOTE: loadedSettings.version may be null for very old config files that
      // pre-date the version field.
      String fileVersion = loadedSettings.version;
      String currentVersion = getReleaseSafeVersion();

      // -----------------------------------------------------------------------
      // Version-change warnings — give the user actionable feedback whenever the
      // config file was written by a different version of Freerouting.
      // -----------------------------------------------------------------------
      if (fileVersion == null) {
        FRLogger.warn(
            "freerouting.json at '"
                + configurationFilePath
                + "' has no version field (very old config file). "
                + "Some settings may not be available and have been reset to their defaults. "
                + "The file will be re-saved with the current version ("
                + currentVersion
                + ").");
      } else {
        int cmp = compareVersionStrings(fileVersion, currentVersion);
        if (cmp < 0) {
          // File was written by an older version — the most common case after an upgrade.
          FRLogger.warn(
              "freerouting.json at '"
                  + configurationFilePath
                  + "' was written by an older version of Freerouting (file: "
                  + fileVersion
                  + ", current: "
                  + currentVersion
                  + ") - re-saving configuration with the updated version string.");
        } else if (cmp > 0) {
          // File was written by a newer version — downgrade scenario.
          FRLogger.warn(
              "freerouting.json at '"
                  + configurationFilePath
                  + "' was written by a newer version of Freerouting (file: "
                  + fileVersion
                  + ", current: "
                  + currentVersion
                  + "). "
                  + "Some settings from the newer version may not be understood or may be"
                  + " ignored.");
        }
      }

      // Always record the current release-safe version in the in-memory object and
      // on disk.  Using the release-safe version (no -SNAPSHOT) means SNAPSHOT
      // rebuilds of the same release never trigger a spurious re-save / migration.
      boolean isSaveNeeded = !currentVersion.equals(fileVersion);
      if (outSaveNeeded != null) {
        outSaveNeeded.set(isSaveNeeded);
      }

      // Apply all the loaded settings to the result if they are not null
      ReflectionUtil.copyFields(loadedSettings, defaultSettings);
      applyExplicitFeatureFlags(rawJson, defaultSettings);
      migrateLegacyTelemetryOptOut(rawJson, defaultSettings);
      defaultSettings.version = currentVersion;

      if (isSaveNeeded && saveOnVersionChange) {
        saveAsJson(defaultSettings);
      }
      loadedSettings = defaultSettings;
    }

    return loadedSettings;
  }

  private static void applyExplicitFeatureFlags(JsonObject rawJson, GlobalSettings target) {
    if (rawJson == null || target == null || target.featureFlags == null) {
      return;
    }
    if (!rawJson.has("feature_flags") || !rawJson.get("feature_flags").isJsonObject()) {
      return;
    }
    JsonObject flagsObj = rawJson.getAsJsonObject("feature_flags");
    if (flagsObj.has("length_tuning")
        && flagsObj.get("length_tuning").isJsonPrimitive()
        && flagsObj.get("length_tuning").getAsJsonPrimitive().isBoolean()) {
      target.featureFlags.lengthTuning = flagsObj.get("length_tuning").getAsBoolean();
    }
    if (flagsObj.has("diff_pair_routing")
        && flagsObj.get("diff_pair_routing").isJsonPrimitive()
        && flagsObj.get("diff_pair_routing").getAsJsonPrimitive().isBoolean()) {
      target.featureFlags.diffPairRouting = flagsObj.get("diff_pair_routing").getAsBoolean();
    }
  }

  private static void migrateLegacyTelemetryOptOut(JsonObject rawJson, GlobalSettings target) {
    if (rawJson == null || target == null) {
      return;
    }
    if (rawJson.has("usage_and_diagnostic_data")
        && rawJson.get("usage_and_diagnostic_data").isJsonObject()) {
      JsonObject usageObj = rawJson.getAsJsonObject("usage_and_diagnostic_data");
      if (usageObj.has("disable_analytics")
          && usageObj.get("disable_analytics").isJsonPrimitive()
          && usageObj.get("disable_analytics").getAsBoolean()) {
        target.usageAndDiagnosticData.basicTelemetry = false;
      }
    }
    if (rawJson.has("user_profile") && rawJson.get("user_profile").isJsonObject()) {
      JsonObject profileObj = rawJson.getAsJsonObject("user_profile");
      if (profileObj.has("allow_telemetry")
          && profileObj.get("allow_telemetry").isJsonPrimitive()
          && !profileObj.get("allow_telemetry").getAsBoolean()) {
        target.usageAndDiagnosticData.basicTelemetry = false;
      }
    }
  }

  /**
   * Saves settings to the default JSON settings file.
   *
   * <p>The {@code version} field is always normalised to the release-safe version (no {@code
   * -SNAPSHOT} suffix) before writing so that SNAPSHOT builds never pollute the stored config with
   * a non-release version string.
   *
   * <p>Throws {@link AccessDeniedException} (subtype of {@link IOException}) when the OS denies
   * write access to the target directory or file. The exception message contains the path; the
   * caller should log an actionable warning advising the user to check permissions and, in Docker
   * deployments, to verify the volume mount configuration.
   */
  public static void saveAsJson(GlobalSettings globalSettings) throws IOException {
    // Make sure that we have the directory structure in place, and create it if it
    // doesn't exist
    try {
      Files.createDirectories(configurationFilePath.getParent());
      try {
        if (configurationFilePath
            .getParent()
            .getFileSystem()
            .supportedFileAttributeViews()
            .contains("posix")) {
          Files.setPosixFilePermissions(
              configurationFilePath.getParent(), PosixFilePermissions.fromString("rwx------"));
        }
      } catch (Exception _) {
        // Ignored on non-POSIX or restricted environments
      }
    } catch (AccessDeniedException e) {
      throw new AccessDeniedException(
          configurationFilePath.getParent().toString(),
          null,
          "Cannot create the user-data directory '"
              + configurationFilePath.getParent()
              + "' — permission denied. freerouting.json cannot be saved. "
              + "Check that the process has write permission on the parent directory. "
              + "In Docker deployments, verify that the volume is mounted with write access.");
    } catch (IOException e) {
      throw new IOException(
          "Failed to create the user-data directory '"
              + configurationFilePath.getParent()
              + "': "
              + e.getMessage()
              + ". freerouting.json cannot be saved.",
          e);
    }

    // Always stamp the file with the release-safe version, regardless of what the
    // caller had set on the object (safety net for all call sites).
    globalSettings.version = getReleaseSafeVersion();

    // Write the settings to the file
    try (Writer writer = Files.newBufferedWriter(configurationFilePath)) {
      GsonProvider.GSON.toJson(globalSettings, writer);
    } catch (AccessDeniedException e) {
      throw new AccessDeniedException(
          configurationFilePath.toString(),
          null,
          "Cannot write freerouting.json to '"
              + configurationFilePath
              + "' — permission denied. Settings won't be persisted. "
              + "Check that the process has write permission on the file and its parent directory. "
              + "In Docker deployments, verify that the volume is mounted with write access.");
    } catch (IOException e) {
      throw new IOException(
          "Failed to write freerouting.json to '"
              + configurationFilePath
              + "': "
              + e.getMessage()
              + ". Settings won't be persisted.",
          e);
    }

    // Enforce owner-only permissions on the settings file if supported
    try {
      if (configurationFilePath.getFileSystem().supportedFileAttributeViews().contains("posix")) {
        Files.setPosixFilePermissions(
            configurationFilePath, PosixFilePermissions.fromString("rw-------"));
      }
    } catch (Exception _) {
      // Ignored on non-POSIX or restricted environments
    }
  }

  /**
   * Sets a property value and permanently saves it into the settings file. settings file. Property
   * names are in the format of "section.property" (eg. "router.max_passes", "gui:input_directory"
   * or "profile-email").
   */
  public static Boolean setDefaultValue(String propertyName, String newValue) {
    try {
      var gs = load();
      gs.setValue(propertyName, newValue);
      saveAsJson(gs);
      return true;
    } catch (Exception e) {
      FRLogger.error("Failed to save property value for: " + propertyName, e);
      return false;
    }
  }

  /** Applies non-router {@code FREEROUTING__} environment variables to this object. */
  public void applyNonRouterEnvironmentVariables() {
    applyNonRouterEnvironmentVariables(System.getenv());
  }

  /**
   * Applies non-router {@code FREEROUTING__} environment variables from the given environment map.
   */
  void applyNonRouterEnvironmentVariables(Map<String, String> environment) {
    // Read all the environment variables that begins with "FREEROUTING__"
    for (var entry : environment.entrySet()) {
      if (entry.getKey().startsWith("FREEROUTING__")) {
        String propertyName =
            entry.getKey().substring("FREEROUTING__".length()).toLowerCase().replace("__", ".");

        // Skip router settings - they're handled by EnvironmentVariablesSource
        // to prevent conflicts with the SettingsMerger
        if (propertyName.startsWith("router.")) {
          continue;
        }

        // Skip user_data_path - handled and locked early by UserDataPathResolver
        if ("user_data_path".equals(propertyName)) {
          continue;
        }

        setValue(propertyName, entry.getValue());
      }
    }
  }

  /**
   * Sets a property value for the current process without saving it to disk. without permanently
   * saving it into the settings file. For scenarios where the settings also needs to be saved in
   * the settings file, use the save() method instead. Property names are in the format of
   * "section.property" (eg. "router.max_passes", "gui:input_directory" or "profile-email").
   */
  public Boolean setValue(String propertyName, String newValue) {
    try {
      if ("cli.progress_format".equalsIgnoreCase(propertyName)) {
        CliApplicationSettings.ProgressFormat parsed =
            CliApplicationSettings.ProgressFormat.parseOrNull(newValue);
        if (parsed == null) {
          FRLogger.warn(
              "Invalid value '"
                  + newValue
                  + "' for 'cli.progress_format'. Supported values: none, ndjson. Keeping '"
                  + cliSettings.progressFormat.name().toLowerCase(Locale.ROOT)
                  + "'.");
          return false;
        }
        cliSettings.progressFormat = parsed;
        return true;
      }
      if ("cli.daemon".equalsIgnoreCase(propertyName)) {
        CliApplicationSettings.DaemonMode parsed =
            CliApplicationSettings.DaemonMode.parseOrNull(newValue);
        if (parsed == null) {
          FRLogger.warn(
              "Invalid value '"
                  + newValue
                  + "' for 'cli.daemon'. Supported values: none, stdio, pipe. Keeping '"
                  + cliSettings.daemon.name().toLowerCase(Locale.ROOT)
                  + "'.");
          return false;
        }
        cliSettings.daemon = parsed;
        return true;
      }
      if ("cli.daemon_pipe".equalsIgnoreCase(propertyName)) {
        if (newValue == null || newValue.isBlank()) {
          FRLogger.warn("Invalid empty value for 'cli.daemon_pipe'.");
          return false;
        }
        cliSettings.daemonPipe = newValue.trim();
        return true;
      }
      if ("cli.daemon_max_frame_bytes".equalsIgnoreCase(propertyName)) {
        if (newValue == null || newValue.isBlank()) {
          FRLogger.warn("Invalid empty value for 'cli.daemon_max_frame_bytes'.");
          return false;
        }
        try {
          int parsedBytes = Integer.parseInt(newValue.trim());
          if (parsedBytes <= 0) {
            FRLogger.warn(
                "Invalid value '"
                    + newValue
                    + "' for 'cli.daemon_max_frame_bytes': must be positive.");
            return false;
          }
          cliSettings.daemonMaxFrameBytes = parsedBytes;
          return true;
        } catch (Exception e) {
          FRLogger.warn(
              "Invalid integer value '" + newValue + "' for 'cli.daemon_max_frame_bytes'.");
          return false;
        }
      }
      if ("cli.daemon_parent_pid".equalsIgnoreCase(propertyName)) {
        if (newValue == null || newValue.isBlank()) {
          FRLogger.warn("Invalid empty value for 'cli.daemon_parent_pid'.");
          return false;
        }
        try {
          long parsedPid = Long.parseLong(newValue.trim());
          if (parsedPid < 0L) {
            FRLogger.warn(
                "Invalid value '"
                    + newValue
                    + "' for 'cli.daemon_parent_pid': must be non-negative.");
            return false;
          }
          cliSettings.daemonParentPid = parsedPid;
          return true;
        } catch (Exception e) {
          FRLogger.warn("Invalid long value '" + newValue + "' for 'cli.daemon_parent_pid'.");
          return false;
        }
      }
      if ("cli.daemon_idle_timeout_seconds".equalsIgnoreCase(propertyName)) {
        if (newValue == null || newValue.isBlank()) {
          FRLogger.warn("Invalid empty value for 'cli.daemon_idle_timeout_seconds'.");
          return false;
        }
        try {
          int parsedSeconds = Integer.parseInt(newValue.trim());
          if (parsedSeconds < 0) {
            FRLogger.warn(
                "Invalid value '"
                    + newValue
                    + "' for 'cli.daemon_idle_timeout_seconds': must be non-negative.");
            return false;
          }
          cliSettings.daemonIdleTimeoutSeconds = parsedSeconds;
          return true;
        } catch (Exception e) {
          FRLogger.warn(
              "Invalid integer value '" + newValue + "' for 'cli.daemon_idle_timeout_seconds'.");
          return false;
        }
      }
      if ("plugin.ui_mode".equalsIgnoreCase(propertyName)) {
        PluginSettings.UiMode parsed = PluginSettings.UiMode.parseOrNull(newValue);
        if (parsed == null) {
          FRLogger.warn(
              "Invalid value '"
                  + newValue
                  + "' for 'plugin.ui_mode'. Supported values: auto, docked, app_window, browser."
                  + " Keeping '"
                  + pluginSettings.uiMode.name().toLowerCase(Locale.ROOT)
                  + "'.");
          return false;
        }
        pluginSettings.uiMode = parsed;
        return true;
      }
      if ("plugin.preview_max_hz".equalsIgnoreCase(propertyName)) {
        if (newValue == null || newValue.isBlank()) {
          FRLogger.warn("Invalid empty value for 'plugin.preview_max_hz'.");
          return false;
        }
        try {
          int parsedHz = Integer.parseInt(newValue.trim());
          if (parsedHz <= 0) {
            FRLogger.warn(
                "Invalid value '" + newValue + "' for 'plugin.preview_max_hz': must be positive.");
            return false;
          }
          pluginSettings.previewMaxHz = parsedHz;
          return true;
        } catch (Exception e) {
          FRLogger.warn("Invalid integer value '" + newValue + "' for 'plugin.preview_max_hz'.");
          return false;
        }
      }
      if ("plugin.cli_path".equalsIgnoreCase(propertyName)) {
        pluginSettings.cliPath = (newValue == null || newValue.isBlank()) ? null : newValue.trim();
        return true;
      }
      if ("plugin.dev_mode".equalsIgnoreCase(propertyName)) {
        Boolean parsed = parseBooleanFlag(newValue, propertyName);
        if (parsed == null) {
          return false;
        }
        pluginSettings.devMode = parsed;
        return true;
      }
      if ("plugin.check_for_updates".equalsIgnoreCase(propertyName)) {
        Boolean parsed = parseBooleanFlag(newValue, propertyName);
        if (parsed == null) {
          return false;
        }
        pluginSettings.checkForUpdates = parsed;
        return true;
      }
      if ("plugin.live_preview".equalsIgnoreCase(propertyName)) {
        Boolean parsed = parseBooleanFlag(newValue, propertyName);
        if (parsed == null) {
          return false;
        }
        pluginSettings.livePreview = parsed;
        return true;
      }
      if (propertyName.startsWith("router.")) {
        String relative = propertyName.substring("router.".length());
        String canonical = LegacyRouterSettingsBridge.canonicalCliPath(relative);
        if (LegacyRouterSettingsBridge.isDeprecatedFlatAutorouterPath(relative)) {
          LegacyRouterSettingsBridge.warnDeprecatedPath(
              "router." + relative, "router." + canonical);
        }
        propertyName = "router." + canonical;
      }
      ReflectionUtil.setFieldValue(this, propertyName, newValue);
      return true;
    } catch (NoSuchFieldException e) {
      FRLogger.warn("Unknown settings property: " + propertyName);
      return false;
    } catch (Exception e) {
      FRLogger.error("Failed to set property value for: " + propertyName, e);
      return false;
    }
  }

  /** Returns the locale currently selected for the application. */
  public Locale getCurrentLocale() {
    return currentLocale;
  }

  private static Boolean parseBooleanFlag(String newValue, String propertyName) {
    if (newValue == null) {
      FRLogger.warn("Invalid boolean value 'null' for '" + propertyName + "'.");
      return null;
    }
    String normalized = newValue.trim().toLowerCase(Locale.ROOT);
    if ("true".equals(normalized) || "1".equals(normalized)) {
      return Boolean.TRUE;
    }
    if ("false".equals(normalized) || "0".equals(normalized)) {
      return Boolean.FALSE;
    }
    FRLogger.warn("Invalid boolean value '" + newValue + "' for '" + propertyName + "'.");
    return null;
  }

  /**
   * Returns {@code true} when the command-line arguments ask for the version ({@code --version}).
   *
   * <p>The entry points check this before anything else is set up (user-data lock, logging,
   * settings file, analytics, GUI or servers), so that a caller can read the version and check that
   * the JAR runs without side effects.
   *
   * @param args command-line arguments to inspect
   * @return whether {@code --version} is one of the arguments
   */
  public static boolean isVersionRequested(String[] args) {
    if (args == null) {
      return false;
    }
    for (String arg : args) {
      if ("--version".equalsIgnoreCase(arg)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns the line printed by {@code --version}, e.g. {@code Freerouting 2.6.0}.
   *
   * @return the product name followed by the version
   */
  public static String getVersionLine() {
    return "Freerouting " + FREEROUTING_VERSION;
  }

  /**
   * Applies supported command-line arguments to these settings.
   *
   * @param args command-line arguments to parse
   */
  public void applyCommandLineArguments(String[] args) {
    for (int i = 0; i < args.length; i++) {
      try {
        if ("-help".equalsIgnoreCase(args[i])
            || "--help".equalsIgnoreCase(args[i])
            || "-h".equalsIgnoreCase(args[i])) {
          showHelpOption = true;
          continue;
        }
        if ("--version".equalsIgnoreCase(args[i])) {
          // handled by the entry points before the settings are parsed
          continue;
        }
        if ("--calculate-benchmark-scores".equalsIgnoreCase(args[i])) {
          CliDeprecationWarnings.warnDeprecatedFlagWithoutReplacement(
              "--calculate-benchmark-scores");
          calculateBenchmarkScores = true;
          continue;
        }
        if (args[i].startsWith("--calculate-benchmark-scores.input=")) {
          CliDeprecationWarnings.warnDeprecatedFlagWithoutReplacement(
              "--calculate-benchmark-scores.input=");
          benchmarkScoresInput =
              args[i].substring("--calculate-benchmark-scores.input=".length()).trim();
          calculateBenchmarkScores = true;
          continue;
        }
        if (args[i].startsWith("--calculate-benchmark-scores.output=")) {
          CliDeprecationWarnings.warnDeprecatedFlagWithoutReplacement(
              "--calculate-benchmark-scores.output=");
          benchmarkScoresOutput =
              args[i].substring("--calculate-benchmark-scores.output=".length()).trim();
          calculateBenchmarkScores = true;
          continue;
        }
        if (args[i].startsWith("--input=")) {
          benchmarkScoresInput = args[i].substring("--input=".length()).trim();
          continue;
        }
        if (args[i].startsWith("--output=")) {
          benchmarkScoresOutput = args[i].substring("--output=".length()).trim();
          continue;
        }
        if (args[i].startsWith("--compare-boards=")) {
          CliDeprecationWarnings.warnDeprecatedFlagWithoutReplacement("--compare-boards=");
          String[] files = args[i].substring("--compare-boards=".length()).split(",");
          if (files.length == 2) {
            compareFile1 = files[0].trim();
            compareFile2 = files[1].trim();
          }
          continue;
        }
        if (args[i].startsWith("--")) {
          // it's a general settings value setter
          // Use split limit=2 so that values containing '=' (e.g. URLs with query strings)
          // are captured correctly as a single token.
          String[] parts = args[i].substring(2).split("=", 2);
          if ((parts.length == 2) && (!Objects.equals(parts[0], "user_data_path"))) {
            if (parts[0].startsWith("debug.")) {
              // handle debug settings
              if ("debug.enable_detailed_logging".equals(parts[0])) {
                debugSettings.enableDetailedLogging = Boolean.parseBoolean(parts[1]);
              } else if ("debug.single_step_execution".equals(parts[0])) {
                debugSettings.singleStepExecution = Boolean.parseBoolean(parts[1]);
              } else if ("debug.trace_insertion_delay".equals(parts[0])) {
                debugSettings.traceInsertionDelay = Integer.parseInt(parts[1]);
              } else if ("debug.filter_by_net".equals(parts[0])) {
                String[] nets = parts[1].split(",");
                for (String net : nets) {
                  debugSettings.filterByNet.add(net.trim().toLowerCase());
                }
              }
            } else {
              setValue(parts[0], parts[1]);
            }
          } else if (!Objects.equals(parts[0], "user_data_path")) {
            FRLogger.warn("Unknown command line argument: " + args[i]);
          }
        } else if (args[i].startsWith("-de")) {
          // the design file(s) are provided - can be DSN, SES, and/or RULES files
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            java.util.List<String> files = new java.util.ArrayList<>();
            int j = i + 1;
            while (j < args.length && !args[j].startsWith("-")) {
              String rawArg = args[j].trim();
              if (new java.io.File(rawArg).exists()) {
                files.add(rawArg);
              } else if (isMultiFileConcatenation(rawArg, DE_VALID_EXTENSIONS)) {
                // Split each argument by '+' to support legacy concatenation (e.g.
                // file1.dsn+file2.rules)
                String[] parts = rawArg.split("\\+");
                for (String part : parts) {
                  if (!part.trim().isEmpty()) {
                    files.add(part.trim());
                  }
                }
              } else {
                files.add(rawArg);
              }
              j++;
            }

            // Track which file types we've seen to ensure only one of each
            boolean hasDsn = false;
            boolean hasSes = false;
            boolean hasRules = false;
            boolean hasKiCadRules = false;
            boolean hasKiCadProject = false;
            boolean hasKiCadBoard = false;

            // Process each file and identify its type by extension
            for (String file : files) {
              file = file.trim();
              if (file.isEmpty()) {
                continue;
              }

              String lowerFile = file.toLowerCase();
              if (lowerFile.endsWith(".dsn")) {
                if (hasDsn) {
                  FRLogger.warn(
                      "Multiple DSN files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                initialInputFile = file;
                hasDsn = true;
              } else if (lowerFile.endsWith(".json")) {
                if (!hasDsn) {
                  initialInputFile = file;
                  hasDsn = true;
                } else {
                  if (hasSes) {
                    FRLogger.warn(
                        "Multiple session files (SES/JSON) provided in -de argument. "
                            + "Only the last one will be used.");
                  }
                  designSessionFilename = file;
                  hasSes = true;
                }
              } else if (lowerFile.endsWith(".ses")) {
                if (hasSes) {
                  FRLogger.warn(
                      "Multiple SES files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                designSessionFilename = file;
                hasSes = true;
              } else if (lowerFile.endsWith(".rules")) {
                if (hasRules) {
                  FRLogger.warn(
                      "Multiple RULES files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                initialRulesFile = file;
                hasRules = true;
              } else if (lowerFile.endsWith(".kicad_dru")) {
                if (hasKiCadRules) {
                  FRLogger.warn(
                      "Multiple KiCad design rules files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                initialKiCadDesignRulesFile = file;
                hasKiCadRules = true;
              } else if (lowerFile.endsWith(".kicad_pro")) {
                if (hasKiCadProject) {
                  FRLogger.warn(
                      "Multiple KiCad project files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                initialKiCadProjectFile = file;
                hasKiCadProject = true;
              } else if (lowerFile.endsWith(".kicad_pcb")) {
                if (hasKiCadBoard) {
                  FRLogger.warn(
                      "Multiple KiCad board files provided in -de argument. "
                          + "Only the last one will be used.");
                }
                initialKiCadBoardFile = file;
                hasKiCadBoard = true;
              } else {
                FRLogger.warn(
                    "Unknown file type in -de argument: "
                        + file
                        + ". Expected .dsn, .json, .ses, .rules, .kicad_dru, .kicad_pro or"
                        + " .kicad_pcb");
              }
            }

            // Skip the processed arguments
            i = j - 1;
          }
        } else if (args[i].startsWith("-di")) {
          // the design directory is provided
          CliDeprecationWarnings.warnDeprecatedFlag("-di", "--gui.input_directory=<dir>");
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            guiSettings.inputDirectory = args[i + 1];
            i++;
          }
        } else if (args[i].startsWith("-do")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            java.util.List<String> outFiles = new java.util.ArrayList<>();
            int j = i + 1;
            while (j < args.length && !args[j].startsWith("-")) {
              String rawArg = args[j].trim();
              if (isMultiFileConcatenation(rawArg, DO_VALID_EXTENSIONS)) {
                String[] parts = rawArg.split("\\+");
                for (String part : parts) {
                  if (!part.trim().isEmpty()) {
                    outFiles.add(part.trim());
                  }
                }
              } else if (!rawArg.isEmpty()) {
                outFiles.add(rawArg);
              }
              j++;
            }
            if (!outFiles.isEmpty()) {
              if (initialOutputFile == null) {
                initialOutputFile = outFiles.get(0);
                for (int k = 1; k < outFiles.size(); k++) {
                  additionalOutputFiles.add(outFiles.get(k));
                }
              } else {
                additionalOutputFiles.addAll(outFiles);
              }
            }
            i = j - 1;
          }
        } else if (args[i].startsWith("-drc")) {
          // DRC-only mode (must be checked before -dr)
          routerSettings.autorouter.enabled = false;
          drcSettings.enabled = true;
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            drcReportFile = new BoardFileDetails();
            drcReportFile.format = FileFormat.DRC_JSON;
            drcReportFile.setFilename(args[i + 1]);
            i++;
          }
        } else if (args[i].startsWith("-dr")) {
          CliDeprecationWarnings.warnDeprecatedFlag("-dr", "-de <design.dsn>+<rules.rules>");
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            initialRulesFile = args[i + 1];
            i++;
          }
        } else if (args[i].startsWith("-mp")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            routerSettings.autorouter.maxPasses = Integer.decode(args[i + 1]);

            if (routerSettings.autorouter.maxPasses < 0) {
              routerSettings.autorouter.maxPasses = 0;
            }
            if (routerSettings.autorouter.maxPasses > 9999) {
              routerSettings.autorouter.maxPasses = 9999;
            }
            // Note: 0 is allowed and means no limit
            i++;
          }
        } else if (args[i].startsWith("-spl")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            routerSettings.autorouter.stagnationPassLimit = Integer.decode(args[i + 1]);
            i++;
          }
        } else if (args[i].startsWith("-mt")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            routerSettings.optimizer.maxThreads = Integer.decode(args[i + 1]);

            if (routerSettings.optimizer.maxThreads < 0) {
              routerSettings.optimizer.maxThreads = 0;
            }
            if (routerSettings.optimizer.maxThreads > 1024) {
              routerSettings.optimizer.maxThreads = 1024;
            }
            i++;
          }
        } else if (args[i].startsWith("-oit")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            try {
              float val = Float.parseFloat(args[i + 1]);
              routerSettings.optimizer.optimizationImprovementThreshold =
                  (val > 0.0f && val < 1.0f) ? val * 100.0f : val;
            } catch (NumberFormatException ignored) {
              // Fall back to existing settings if parsing fails
            }
            i++;
          }
        } else if (args[i].startsWith("-us")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            routerSettings.optimizer.boardUpdateStrategy = BoardUpdateStrategy.GLOBAL_OPTIMAL;
            i++;
          }
        } else if (args[i].startsWith("-is")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            String op = args[i + 1].toLowerCase().trim();
            routerSettings.optimizer.itemSelectionStrategy =
                op.startsWith("prio")
                    ? ItemSelectionStrategy.PRIORITIZED
                    : ItemSelectionStrategy.SEQUENTIAL;
            i++;
          }
        } else if ("-l".equals(args[i])) {
          String localeString = "";
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            localeString = args[i + 1].toLowerCase().replace("-", "_");
            i++;
          }

          // the locale is provided
          if (localeString.startsWith("en")) {
            currentLocale = Locale.ENGLISH;
          } else if (localeString.startsWith("de")) {
            currentLocale = Locale.GERMAN;
          } else if (localeString.startsWith("zh_tw")) {
            currentLocale = Locale.TRADITIONAL_CHINESE;
          } else if (localeString.startsWith("zh")) {
            currentLocale = Locale.SIMPLIFIED_CHINESE;
          } else if (localeString.startsWith("hi")) {
            currentLocale = Locale.forLanguageTag("hi-IN");
          } else if (localeString.startsWith("es")) {
            currentLocale = Locale.forLanguageTag("es-ES");
          } else if (localeString.startsWith("it")) {
            currentLocale = Locale.forLanguageTag("it-IT");
          } else if (localeString.startsWith("fr")) {
            currentLocale = Locale.FRENCH;
          } else if (localeString.startsWith("ar")) {
            currentLocale = Locale.forLanguageTag("ar-EG");
          } else if (localeString.startsWith("bn")) {
            currentLocale = Locale.forLanguageTag("bn-BD");
          } else if (localeString.startsWith("ru")) {
            currentLocale = Locale.forLanguageTag("ru-RU");
          } else if (localeString.startsWith("pt_br")) {
            currentLocale = Locale.forLanguageTag("pt-BR");
          } else if (localeString.startsWith("pt")) {
            currentLocale = Locale.forLanguageTag("pt-PT");
          } else if (localeString.startsWith("ja")) {
            currentLocale = Locale.JAPANESE;
          } else if (localeString.startsWith("ko")) {
            currentLocale = Locale.KOREAN;
          } else if (localeString.startsWith("pl")) {
            currentLocale = Locale.forLanguageTag("pl-PL");
          } else if (localeString.startsWith("nl")) {
            currentLocale = Locale.forLanguageTag("nl-NL");
          } else if (localeString.startsWith("tr")) {
            currentLocale = Locale.forLanguageTag("tr-TR");
          } else if (localeString.startsWith("vi")) {
            currentLocale = Locale.forLanguageTag("vi-VN");
          } else if (localeString.startsWith("id")) {
            currentLocale = Locale.forLanguageTag("id-ID");
          } else if (localeString.startsWith("uk")) {
            currentLocale = Locale.forLanguageTag("uk-UA");
          } else if (localeString.startsWith("cs")) {
            currentLocale = Locale.forLanguageTag("cs-CZ");
          } else if (localeString.startsWith("hu")) {
            currentLocale = Locale.forLanguageTag("hu-HU");
          } else if (localeString.startsWith("th")) {
            currentLocale = Locale.forLanguageTag("th-TH");
          } else if (localeString.startsWith("sv")) {
            currentLocale = Locale.forLanguageTag("sv-SE");
          } else if (localeString.startsWith("ro")) {
            currentLocale = Locale.forLanguageTag("ro-RO");
          } else if (localeString.startsWith("ca")) {
            currentLocale = Locale.forLanguageTag("ca-ES");
          } else if (localeString.startsWith("da")) {
            currentLocale = Locale.forLanguageTag("da-DK");
          } else if (localeString.startsWith("el")) {
            currentLocale = Locale.forLanguageTag("el-GR");
          } else if (localeString.startsWith("fi")) {
            currentLocale = Locale.forLanguageTag("fi-FI");
          } else if (localeString.startsWith("he")) {
            currentLocale = Locale.forLanguageTag("he-IL");
          } else if (localeString.startsWith("hr")) {
            currentLocale = Locale.forLanguageTag("hr-HR");
          } else if (localeString.startsWith("lt")) {
            currentLocale = Locale.forLanguageTag("lt-LT");
          } else if (localeString.startsWith("nb")) {
            currentLocale = Locale.forLanguageTag("nb-NO");
          } else if (localeString.startsWith("sk")) {
            currentLocale = Locale.forLanguageTag("sk-SK");
          } else if (localeString.startsWith("sl")) {
            currentLocale = Locale.forLanguageTag("sl-SI");
          }

        } else if (args[i].startsWith("-dl")) {
          CliDeprecationWarnings.warnDeprecatedFlag("-dl", "--logging.file.enabled=false");
          logging.file.enabled = false;
        } else if (args[i].startsWith("-host")) {
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            runtimeEnvironment.host = args[i + 1].trim();
            i++;
          }
        } else if (args[i].startsWith("-help")) {
          showHelpOption = true;
        } else if (args[i].startsWith("-inc")) {
          // ignore net class(es)
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            routerSettings.autorouter.ignoreNetClasses = args[i + 1].split(",");
            i++;
          }
        } else if (args[i].startsWith("-dct")) {
          CliDeprecationWarnings.warnDeprecatedFlag(
              "-dct", "--gui.dialog_confirmation_timeout=<seconds>");
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            guiSettings.dialogConfirmationTimeout = Integer.parseInt(args[i + 1]);

            if (guiSettings.dialogConfirmationTimeout <= 0) {
              guiSettings.dialogConfirmationTimeout = 0;
            }
            i++;
          }
        } else if (args[i].startsWith("-ll")) {
          // get the log level from the command line arguments
          // and save it to the settings
          CliDeprecationWarnings.warnDeprecatedFlag("-ll", "--logging.console.level=<level>");
          if (args.length > i + 1 && !args[i + 1].startsWith("-")) {
            logging.console.level = args[i + 1].toUpperCase();
            i++;
          }
        } else {
          FRLogger.warn("Unknown command line argument: " + args[i]);
        }
      } catch (Exception e) {
        FRLogger.error("There was a problem parsing the '" + args[i] + "' parameter", e);
      }
    }
  }

  /** Returns the configured design input directory. */
  public String getDesignDir() {
    return guiSettings.inputDirectory;
  }

  /** Returns the configured maximum router passes. */
  public int getMaxPasses() {
    Integer maxPasses =
        routerSettings.autorouter != null ? routerSettings.autorouter.maxPasses : null;
    return maxPasses != null ? maxPasses : 0;
  }

  /** Returns the configured optimizer thread count. */
  public int getNumThreads() {
    return routerSettings.optimizer.maxThreads;
  }

  /** Returns the configured optimizer board-update strategy. */
  public BoardUpdateStrategy getBoardUpdateStrategy() {
    return routerSettings.optimizer.boardUpdateStrategy;
  }

  /** Returns the configured optimizer item-selection strategy. */
  public ItemSelectionStrategy getItemSelectionStrategy() {
    return routerSettings.optimizer.itemSelectionStrategy;
  }

  public static final java.util.Set<String> DE_VALID_EXTENSIONS =
      java.util.Set.of(".dsn", ".json", ".ses", ".rules", ".kicad_dru", ".kicad_pro", ".kicad_pcb");

  public static final java.util.Set<String> DO_VALID_EXTENSIONS =
      java.util.Set.of(".ses", ".dsn", ".scr", ".rules", ".json", ".drc", ".frb", ".kicad_pcb");

  /**
   * Checks if a command line argument string represents a '+' concatenated list of multiple file
   * paths (e.g. "file1.dsn+file2.rules" or "out.ses+out.kicad_pcb"), rather than a single file path
   * that happens to contain a '+' character in its name or directory (e.g. "board+rev1.dsn",
   * "board.v1+final.dsn", or "mechkeys_MF68+10--unrouted.ses").
   */
  public static boolean isMultiFileConcatenation(
      String rawArg, java.util.Set<String> validExtensions) {
    if (rawArg == null || !rawArg.contains("+")) {
      return false;
    }
    String[] parts = rawArg.split("\\+", -1);
    if (parts.length < 2) {
      return false;
    }
    for (String part : parts) {
      String trimmed = part.trim();
      if (trimmed.isEmpty()) {
        return false;
      }
      // Each file in a '+' concatenation must have a file extension
      int lastSlash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
      int lastDot = trimmed.lastIndexOf('.');
      if (lastDot <= lastSlash || lastDot == trimmed.length() - 1) {
        return false;
      }
      String ext = trimmed.substring(lastDot).toLowerCase(java.util.Locale.ROOT);
      if (validExtensions != null && !validExtensions.contains(ext)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Checks if a command line argument string represents a '+' concatenated list of multiple file
   * paths with any valid file extension.
   */
  public static boolean isMultiFileConcatenation(String rawArg) {
    return isMultiFileConcatenation(rawArg, null);
  }
}
