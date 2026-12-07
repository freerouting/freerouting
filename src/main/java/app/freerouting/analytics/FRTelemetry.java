package app.freerouting.analytics;

import app.freerouting.analytics.dto.Properties;
import app.freerouting.analytics.dto.Traits;
import app.freerouting.analytics.model.ActorType;
import app.freerouting.analytics.model.JobLifecycleStatus;
import app.freerouting.analytics.model.PipelineType;
import app.freerouting.constants.Constants;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.util.gson.GsonProvider;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Manages telemetry identity, application events, and API usage events. */
@SuppressWarnings("AbbreviationAsWordInName")
public final class FRTelemetry {

  private static final HashMap<String, String> appLocationTable;
  private static AnalyticsClient analytics;
  private static GlobalSettings globalSettings;
  private static String permanentUserId;
  private static String permanentUserEmail;
  private static String appPreviousLocation = "";
  private static String appCurrentLocation = "";
  private static String appWindowTitle = "";
  private static long appStartedAt;
  private static int sessionCount;
  private static long totalAutorouterRuntime;
  private static long totalRouteOptimizerRuntime;
  private static long autorouterStartedAt;
  private static long routeOptimizerStartedAt;
  private static String sessionId;

  private static PipelineType currentPipeline = PipelineType.CLI;
  private static ActorType currentActorType = ActorType.AUTOMATED_BATCH;
  private static String currentIntegrationTool = "Freerouting";
  private static String currentIntegrationVersion = "";

  /**
   * Sets the active global settings reference for analytics trait and event generation.
   *
   * @param settings the active global settings
   */
  public static void setGlobalSettings(GlobalSettings settings) {
    globalSettings = settings;
  }

  static {
    appLocationTable = new HashMap<String, String>();
    appLocationTable.put("app.freerouting.gui.board.BoardFrame", "app.freerouting.gui/Board");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowVisibility",
        "app.freerouting.gui/Appearance/Visibility");
    appLocationTable.put(
        "app.freerouting.gui.controls.ColorManager", "app.freerouting.gui/Appearance/Colors");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowDisplayMisc",
        "app.freerouting.gui/Appearance/Misc");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowSelectParameter",
        "app.freerouting.gui/Settings/Selection");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowRouteParameter",
        "app.freerouting.gui/Settings/Routing");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowAutorouteParameter",
        "app.freerouting.gui/Settings/Auto-router");
    appLocationTable.put(
        "app.freerouting.gui.WindowAutorouteDetailParameter",
        "app.freerouting.gui/Settings/Auto-router/Details");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowMoveParameter",
        "app.freerouting.gui/Settings/Controls");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowClearanceMatrix",
        "app.freerouting.gui/Rules/ClearanceMatrix");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowVia", "app.freerouting.gui/Rules/Vias");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowNets", "app.freerouting.gui/Rules/Nets");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowNetClasses",
        "app.freerouting.gui/Rules/NetClasses");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowPackages",
        "app.freerouting.gui/Information/LibraryPackages");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowPadstacks",
        "app.freerouting.gui/Information/LibraryPadstacks");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowComponents",
        "app.freerouting.gui/Information/PlacedComponents");
    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowIncompletes",
        "app.freerouting.gui/Information/Incompletes");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowLengthViolations",
        "app.freerouting.gui/Information/LengthViolations");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowClearanceViolations",
        "app.freerouting.gui/Information/ClearanceViolations");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowUnconnectedRoute",
        "app.freerouting.gui/Information/UnconnectedRoutes");
    appLocationTable.put(
        "app.freerouting.gui.windows.routing.WindowRouteStubs",
        "app.freerouting.gui/Information/RouteStubs");

    appLocationTable.put(
        "app.freerouting.gui.windows.board.WindowAbout", "app.freerouting.gui/Help/About");
    appLocationTable.put("select_button", "app.freerouting.gui/Board/Toolbar/Select");
    appLocationTable.put("route_button", "app.freerouting.gui/Board/Toolbar/Route");
    appLocationTable.put("drag_button", "app.freerouting.gui/Board/Toolbar/Drag");
    appLocationTable.put("autoroute_button", "app.freerouting.gui/Board/Toolbar/Autorouter");
    appLocationTable.put("undo_button", "app.freerouting.gui/Board/Toolbar/Undo");
    appLocationTable.put("redo_button", "app.freerouting.gui/Board/Toolbar/Redo");
    appLocationTable.put("incompletes_button", "app.freerouting.gui/Board/Toolbar/Incompletes");
    appLocationTable.put("violation_button", "app.freerouting.gui/Board/Toolbar/Violations");
    appLocationTable.put("display_all_button", "app.freerouting.gui/Board/Toolbar/ZoomAll");
    appLocationTable.put("display_region_button", "app.freerouting.gui/Board/Toolbar/ZoomRegion");
    appLocationTable.put("file_save_menuitem", "app.freerouting.gui/Board/Menu/File/Save");
    appLocationTable.put(
        "file_save_and_exit_menuitem", "app.freerouting.gui/Board/Menu/File/SaveAndExit");
    appLocationTable.put(
        "file_cancel_and_exit_menuitem", "app.freerouting.gui/Board/Menu/File/CancelAndExit");
    appLocationTable.put("fileSaveAsMenuitem", "app.freerouting.gui/Board/Menu/File/SaveAs");
    appLocationTable.put(
        "file_write_logfile_menuitem", "app.freerouting.gui/Board/Menu/File/MacroRecording");
    appLocationTable.put(
        "file_replay_logfile_menuitem", "app.freerouting.gui/Board/Menu/File/MacroPlayback");
    appLocationTable.put(
        "file_save_settings_menuitem", "app.freerouting.gui/Board/Menu/File/SaveGUISettings");
    appLocationTable.put(
        "file_write_session_file_menuitem", "app.freerouting.gui/Board/Menu/File/ExportAsSpecctra");
    appLocationTable.put(
        "file_write_fusion_session_script_menuitem",
        "app.freerouting.gui/Board/Menu/File/ExportAsFusionScript");
    appLocationTable.put(
        "displayVisibilityMenuitem", "app.freerouting.gui/Board/Menu/Appearance/Visibility");
    appLocationTable.put(
        "displayColorsMenuitem", "app.freerouting.gui/Board/Menu/Appearance/Colors");
    appLocationTable.put(
        "displayMiscellaneousMenuitem", "app.freerouting.gui/Board/Menu/Appearance/Miscellaneous");
    appLocationTable.put(
        "settingsSelectionMenuitem", "app.freerouting.gui/Board/Menu/Settings/Selection");
    appLocationTable.put(
        "settingsRoutingMenuitem", "app.freerouting.gui/Board/Menu/Settings/Routing");
    appLocationTable.put(
        "settingsAutorouterMenuitem", "app.freerouting.gui/Board/Menu/Settings/AutoRouter");
    appLocationTable.put(
        "settingsControlsMenuitem", "app.freerouting.gui/Board/Menu/Settings/Controls");
    appLocationTable.put(
        "rulesClearanceMenuitem", "app.freerouting.gui/Board/Menu/Rules/ClearanceMatrix");
    appLocationTable.put("rulesViasMenuitem", "app.freerouting.gui/Board/Menu/Rules/Vias");
    appLocationTable.put("rulesNetsMenuitem", "app.freerouting.gui/Board/Menu/Rules/Nets");
    appLocationTable.put(
        "rulesNetClassMenuitem", "app.freerouting.gui/Board/Menu/Rules/NetClasses");
    appLocationTable.put("infoPackagesMenuitem", "app.freerouting.gui/Board/Menu/Info/Packages");
    appLocationTable.put("infoPadstacksMenuitem", "app.freerouting.gui/Board/Menu/Info/Padstacks");
    appLocationTable.put(
        "infoComponentsMenuitem", "app.freerouting.gui/Board/Menu/Info/Components");
    appLocationTable.put(
        "infoIncompletesMenuitem", "app.freerouting.gui/Board/Menu/Info/IncompleteRoutes");
    appLocationTable.put(
        "infoLengthViolationsMenuitem", "app.freerouting.gui/Board/Menu/Info/LengthViolations");
    appLocationTable.put(
        "infoClearanceViolationsMenuitem",
        "app.freerouting.gui/Board/Menu/Info/ClearanceViolations");
    appLocationTable.put(
        "infoUnconnectedRoutesMenuitem", "app.freerouting.gui/Board/Menu/Info/UnconnectedRoutes");
    appLocationTable.put(
        "infoRouteStubsMenuitem", "app.freerouting.gui/Board/Menu/Info/RoutedStubs");

    appLocationTable.put(
        "otherDeleteAllTracksMenuitem",
        "app.freerouting.gui/Board/Menu/Other/DeleteAllTracksAndVias");
    appLocationTable.put("helpAboutMenuitem", "app.freerouting.gui/Board/Menu/Help/About");
  }

  private FRTelemetry() {}

  /**
   * Configures the analytics client used for subsequent events.
   *
   * @param libraryVersion the Freerouting version reported to the backend
   * @param key the analytics access key
   */
  public static void setAccessKey(String libraryVersion, String key) {
    // analytics = new BigQueryClient(libraryVersion, key);
    analytics = new FreeroutingAnalyticsClient(libraryVersion, key);
  }

  /**
   * Sets the persistent identity used for GUI analytics events.
   *
   * @param userId the persistent user identifier
   * @param userEmail the user's email address
   */
  public static void setUserId(String userId, String userEmail) {
    permanentUserId = userId;
    permanentUserEmail = userEmail;
  }

  private static void identifyUser(String userId, Map<String, String> traits) {
    if (analytics == null) {
      return;
    }

    try {
      Traits t = new Traits();
      t.putAll(traits);

      analytics.identify(userId, null, t);
    } catch (Exception e) {
      FRLogger.error("Exception in FRTelemetry.identifyUser: " + e.getMessage(), e);
    }
  }

  /**
   * Configures the execution context (pipeline, actor classification, and host integration tool)
   * used to annotate all outgoing analytics events.
   *
   * @param pipeline the active execution pipeline
   * @param actorType the active actor classification
   * @param integrationTool the EDA or AI host tool name
   * @param integrationVersion the EDA or AI host tool version
   */
  public static void setExecutionContext(
      PipelineType pipeline,
      ActorType actorType,
      String integrationTool,
      String integrationVersion) {
    if (pipeline != null) {
      currentPipeline = pipeline;
    }
    if (actorType != null) {
      currentActorType = actorType;
    }
    if (integrationTool != null && !integrationTool.isBlank()) {
      currentIntegrationTool = integrationTool;
    }
    if (integrationVersion != null) {
      currentIntegrationVersion = integrationVersion;
    }
  }

  /** Gets the active pipeline type. */
  public static PipelineType getCurrentPipeline() {
    return currentPipeline;
  }

  /** Gets the active actor type. */
  public static ActorType getCurrentActorType() {
    return currentActorType;
  }

  /** Gets the active integration tool name. */
  public static String getCurrentIntegrationTool() {
    return currentIntegrationTool;
  }

  /** Gets the active integration tool version. */
  public static String getCurrentIntegrationVersion() {
    return currentIntegrationVersion;
  }

  private static void identifyAnonymous(String anonymousId, Map<String, String> traits) {
    if (analytics == null) {
      return;
    }

    try {
      Traits t = new Traits();
      t.putAll(traits);

      analytics.identify(null, anonymousId, t);
    } catch (Exception e) {
      FRLogger.error("Exception in FRTelemetry.identifyAnonymous: " + e.getMessage(), e);
    }
  }

  private static boolean isExtendedTelemetryEnabled() {
    return globalSettings != null && globalSettings.usageAndDiagnosticData.extendedTelemetry;
  }

  private static void trackAnonymousAction(
      String anonymousId, String action, Map<String, String> properties) {
    if (analytics == null) {
      return;
    }

    if (!isEventTrackingEnabled(action)) {
      return;
    }

    try {
      boolean extended = isExtendedTelemetryEnabled();

      Properties p = new Properties();
      p.put("current_time_utc", Instant.now().toString());
      if (extended && anonymousId != null) {
        p.put("user_id", anonymousId);
        if (permanentUserEmail != null && !permanentUserEmail.isBlank()) {
          p.put("user_email", permanentUserEmail);
        }
      }
      p.put("app_current_location", appCurrentLocation);
      p.put("app_previous_location", appPreviousLocation);
      p.put("app_window_title", appWindowTitle);
      p.put("pipeline", currentPipeline.name());
      p.put("actor_type", currentActorType.name());
      p.put("integration_tool", currentIntegrationTool);
      if (currentIntegrationVersion != null && !currentIntegrationVersion.isBlank()) {
        p.put("integration_version", currentIntegrationVersion);
      }
      if (sessionId != null) {
        p.put("session_id", sessionId);
      }
      if (properties != null) {
        for (Map.Entry<String, String> entry : properties.entrySet()) {
          String key = entry.getKey();
          if (!extended && isRestrictedBasicProperty(key)) {
            continue;
          }
          p.put(key, entry.getValue());
        }
      }

      String effectiveAnonymousId = extended ? anonymousId : null;
      analytics.track(null, effectiveAnonymousId, action, p);
    } catch (Exception e) {
      FRLogger.error("Exception in FRTelemetry.trackAnonymousAction: " + e.getMessage(), e);
    }
  }

  private static boolean isRestrictedBasicProperty(String key) {
    return "user_id".equals(key)
        || "user_email".equals(key)
        || "profile_id".equals(key)
        || "profile_email".equals(key)
        || "api_request".equals(key)
        || "api_response".equals(key);
  }

  private static boolean isEventTrackingEnabled(String action) {
    if (globalSettings == null) {
      return true;
    }
    return switch (action) {
      case "Window Changed" -> globalSettings.usageAndDiagnosticData.trackWindowChanged;
      case "Button Clicked" -> globalSettings.usageAndDiagnosticData.trackButtonClicked;
      default -> true;
    };
  }

  /** Sends the current persistent identity traits when extended telemetry is enabled. */
  public static void identify() {
    if (!isExtendedTelemetryEnabled()) {
      return;
    }
    identifyAnonymous(permanentUserId, buildIdentifyTraits());
  }

  /**
   * Re-sends the current profile traits after the user updates email or consent settings. Keeps
   * {@code first_seen} stable so returning users are not misclassified as new.
   */
  public static void refreshIdentity() {
    if (!isExtendedTelemetryEnabled()) {
      return;
    }
    identifyAnonymous(permanentUserId, buildIdentifyTraits());
  }

  private static Map<String, String> buildIdentifyTraits() {
    Map<String, String> traits = new HashMap<>();
    traits.put("anonymous", "false");
    traits.put("user_id", permanentUserId);
    traits.put("user_email", permanentUserEmail);
    String firstSeen = (globalSettings != null) ? globalSettings.statistics.startTime : null;
    if (firstSeen == null || firstSeen.isBlank()) {
      firstSeen = Instant.now().toString();
    }
    traits.put("first_seen", firstSeen);
    traits.put(
        "client_version",
        globalSettings != null ? globalSettings.version : Constants.FREEROUTING_VERSION);
    traits.put("os_name", System.getProperty("os.name"));
    traits.put("os_version", System.getProperty("os.version"));
    traits.put("system_language", Locale.getDefault().toString());
    traits.put(
        "gui_language",
        (globalSettings != null && globalSettings.currentLocale != null)
            ? globalSettings.currentLocale.toString()
            : Locale.getDefault().toString());
    traits.put("pipeline", currentPipeline.name());
    traits.put("actor_type", currentActorType.name());
    traits.put("integration_tool", currentIntegrationTool);
    traits.put("extended_telemetry", Boolean.toString(isExtendedTelemetryEnabled()));
    traits.put(
        "allow_contact",
        Boolean.toString(
            globalSettings != null && globalSettings.userProfileSettings.isContactAllowed));
    return traits;
  }

  /** Emitted when the user saves profile settings. Only sent when extended telemetry is enabled. */
  public static void profileUpdated() {
    if (!isExtendedTelemetryEnabled()) {
      return;
    }
    Map<String, String> properties = new HashMap<>();
    properties.put("user_email", permanentUserEmail);
    properties.put(
        "allow_contact", Boolean.toString(globalSettings.userProfileSettings.isContactAllowed));
    properties.put("extended_telemetry", Boolean.toString(isExtendedTelemetryEnabled()));
    trackAnonymousAction(permanentUserId, "Profile Updated", properties);
  }

  /**
   * Records the current application window location.
   *
   * @param windowClassName the class name associated with the window
   * @param windowTitle the visible window title
   */
  public static void setAppLocation(String windowClassName, String windowTitle) {
    windowClassName = translateClassNameToUrl(windowClassName);

    if (Objects.equals(appPreviousLocation, windowClassName)) {
      return;
    }

    appPreviousLocation = appCurrentLocation;
    appCurrentLocation = windowClassName;
    appWindowTitle = windowTitle;

    Properties p = new Properties();
    trackAnonymousAction(permanentUserId, "Window Changed", p);
  }

  /**
   * Records a GUI button click.
   *
   * @param buttonClassName the class name associated with the button
   * @param buttonText the visible button text
   */
  public static void buttonClicked(String buttonClassName, String buttonText) {
    buttonClassName = translateClassNameToUrl(buttonClassName);

    Properties p = new Properties();
    p.put("button_name", buttonClassName);
    trackAnonymousAction(permanentUserId, "Button Clicked", p);
  }

  private static String translateClassNameToUrl(String appLocation) {
    if (appLocationTable.containsKey(appLocation)) {
      return appLocationTable.get(appLocation);
    } else {
      return appLocation.replace("app.freerouting.gui.", "app.freerouting.gui/");
    }
  }

  /**
   * Enables or disables analytics delivery.
   *
   * @param enabled whether analytics events should be sent
   */
  public static void setEnabled(boolean enabled) {
    if (analytics == null) {
      return;
    }

    analytics.setEnabled(enabled);
  }

  /**
   * Records application startup metadata.
   *
   * @param freeroutingVersion the application version
   * @param freeroutingBuildDate the application build date
   * @param commandLineArguments the original command-line arguments
   * @param osName the operating-system name
   * @param osArchitecture the operating-system architecture
   * @param osVersion the operating-system version
   * @param javaVersion the Java runtime version
   * @param javaVendor the Java runtime vendor
   * @param systemLanguage the system locale
   * @param guiLanguage the GUI locale
   * @param cpuCoreCount the number of available CPU cores
   * @param ramAmount the installed RAM amount
   * @param cpuScore the single-threaded CPU benchmark score
   * @param host the host application identifier
   * @param width the screen width
   * @param height the screen height
   * @param dpi the screen density
   */
  public static void appStarted(
      String freeroutingVersion,
      String freeroutingBuildDate,
      String commandLineArguments,
      String osName,
      String osArchitecture,
      String osVersion,
      String javaVersion,
      String javaVendor,
      Locale systemLanguage,
      Locale guiLanguage,
      int cpuCoreCount,
      long ramAmount,
      int cpuScore,
      String host,
      int width,
      int height,
      int dpi) {
    sessionId = UUID.randomUUID().toString();
    appStartedAt = Instant.now().getEpochSecond();

    Map<String, String> properties = new HashMap<>();
    properties.put("session_id", sessionId);
    properties.put("build_version", freeroutingVersion);
    properties.put("build_date", freeroutingBuildDate);
    properties.put("os_name", osName);
    properties.put("os_architecture", osArchitecture);
    properties.put("os_version", osVersion);
    properties.put("java_version", javaVersion);
    properties.put("java_vendor", javaVendor);
    properties.put("system_language", systemLanguage.toString());
    properties.put("gui_language", guiLanguage.toString());
    properties.put("cpu_core_count", Integer.toString(cpuCoreCount));
    properties.put("ram_amount", Long.toString(ramAmount));
    properties.put("cpu_score", Integer.toString(cpuScore));
    properties.put("host", host);
    properties.put("screen_width", Integer.toString(width));
    properties.put("screen_height", Integer.toString(height));
    properties.put("screen_dpi", Integer.toString(dpi));
    trackAnonymousAction(permanentUserId, "Application Started", properties);
  }

  /** Records application shutdown and the accumulated session statistics. */
  public static void appClosed() {
    Map<String, String> properties = new HashMap<>();
    if (sessionId != null) {
      properties.put("session_id", sessionId);
    }
    properties.put("session_count", String.valueOf(sessionCount));
    properties.put("total_autorouter_runtime", String.valueOf(totalAutorouterRuntime));
    properties.put("total_route_optimizer_runtime", String.valueOf(totalRouteOptimizerRuntime));
    properties.put(
        "application_runtime", String.valueOf(Instant.now().getEpochSecond() - appStartedAt));
    if (globalSettings != null) {
      properties.put("statistics_start_time", globalSettings.statistics.startTime);
      properties.put("statistics_end_time", globalSettings.statistics.endTime);
      properties.put(
          "statistics_sessions_total", String.valueOf(globalSettings.statistics.sessionsTotal));
      properties.put(
          "statistics_jobs_started", String.valueOf(globalSettings.statistics.jobsStarted));
      properties.put(
          "statistics_jobs_completed", String.valueOf(globalSettings.statistics.jobsCompleted));
    }

    trackAnonymousAction(permanentUserId, "Application Closed", properties);
    flush(1000);
  }

  /**
   * Flushes any pending asynchronous analytics delivery tasks, waiting up to {@code timeoutMs}.
   *
   * @param timeoutMs maximum time to wait in milliseconds
   */
  public static void flush(long timeoutMs) {
    if (analytics != null) {
      analytics.flush(timeoutMs);
    }
  }

  /** Records the start of an autorouter session. */
  public static void autorouterStarted() {
    autorouterStartedAt = Instant.now().getEpochSecond();
    sessionCount++;

    Map<String, String> properties = new HashMap<>();
    if (globalSettings != null) {
      properties.put("settings", GsonProvider.GSON.toJson(globalSettings.routerSettings));
    }
    properties.put("session_count", String.valueOf(sessionCount));

    trackAnonymousAction(permanentUserId, "Auto-router Started", properties);
  }

  /**
   * Records the completion metrics of an autorouter session.
   *
   * @param netsTotal the total number of nets, or {@code null}
   * @param netsIncomplete the number of incomplete nets, or {@code null}
   * @param clearanceViolations the number of clearance violations, or {@code null}
   * @param boardHash the resulting board hash, or {@code null}
   * @param normalizedScore the resulting normalized score, or {@code null}
   */
  public static void autorouterFinished(
      Integer netsTotal,
      Integer netsIncomplete,
      Integer clearanceViolations,
      String boardHash,
      Float normalizedScore) {
    long autorouterFinishedAt = Instant.now().getEpochSecond();
    long autorouterRuntime = autorouterFinishedAt - autorouterStartedAt;
    totalAutorouterRuntime += autorouterRuntime;

    Map<String, String> properties = new HashMap<>();
    properties.put("session_count", String.valueOf(sessionCount));
    properties.put("autorouter_runtime", String.valueOf(autorouterRuntime));
    if (netsTotal != null) {
      properties.put("nets_total", Integer.toString(netsTotal));
    }
    if (netsIncomplete != null) {
      properties.put("nets_incomplete", Integer.toString(netsIncomplete));
    }
    if (clearanceViolations != null) {
      properties.put("clearanceViolations", Integer.toString(clearanceViolations));
    }
    if (boardHash != null) {
      properties.put("board_hash", boardHash);
    }
    if (normalizedScore != null) {
      properties.put("normalized_score", Float.toString(normalizedScore));
    }

    trackAnonymousAction(permanentUserId, "Auto-router Finished", properties);
  }

  /** Records the start of a route-optimizer session. */
  public static void routeOptimizerStarted() {
    routeOptimizerStartedAt = Instant.now().getEpochSecond();

    Map<String, String> properties = new HashMap<>();
    if (globalSettings != null) {
      properties.put("settings", GsonProvider.GSON.toJson(globalSettings.routerSettings));
    }
    properties.put("session_count", String.valueOf(sessionCount));
    trackAnonymousAction(permanentUserId, "Route Optimizer Started", properties);
  }

  /** Records the completion of a route-optimizer session. */
  public static void routeOptimizerFinished() {
    long routeOptimizerFinishedAt = Instant.now().getEpochSecond();
    long routeOptimizerRuntime = routeOptimizerFinishedAt - routeOptimizerStartedAt;
    totalRouteOptimizerRuntime += routeOptimizerRuntime;

    Map<String, String> properties = new HashMap<>();
    if (globalSettings != null) {
      properties.put("settings", GsonProvider.GSON.toJson(globalSettings.routerSettings));
    }
    properties.put("session_count", String.valueOf(sessionCount));
    properties.put("route_optimizer_runtime", String.valueOf(routeOptimizerRuntime));

    trackAnonymousAction(permanentUserId, "Route Optimizer Finished", properties);
  }

  /**
   * Records that a board file was loaded.
   *
   * @param fileFormat the input file format
   * @param fileDetails serialized file statistics
   */
  public static void fileLoaded(String fileFormat, String fileDetails) {
    Map<String, String> properties = new HashMap<>();
    properties.put("file_format", fileFormat);
    properties.put("file_details", fileDetails);

    trackAnonymousAction(permanentUserId, "File Loaded", properties);
  }

  /**
   * Records board metadata after loading.
   *
   * @param hostName the source CAD host name
   * @param hostVersion the source CAD host version
   * @param layerCount the number of board layers
   * @param componentCount the number of components
   * @param netCount the number of nets
   */
  public static void boardLoaded(
      String hostName, String hostVersion, int layerCount, int componentCount, int netCount) {
    Map<String, String> properties = new HashMap<>();
    properties.put("cad_host_name", hostName);
    properties.put("hostVersion", hostVersion);
    properties.put("layerCount", Integer.toString(layerCount));
    properties.put("component_count", Integer.toString(componentCount));
    properties.put("netCount", Integer.toString(netCount));

    trackAnonymousAction(permanentUserId, "Board Loaded", properties);
  }

  /**
   * Records that a board file was saved.
   *
   * @param fileFormat the output file format
   * @param fileDetails serialized file statistics
   */
  public static void fileSaved(String fileFormat, String fileDetails) {
    Map<String, String> properties = new HashMap<>();
    properties.put("file_format", fileFormat);

    trackAnonymousAction(permanentUserId, "File Saved", properties);
  }

  /**
   * Records an exception raised by the application.
   *
   * @param localizedMessage the user-facing exception message
   * @param e the exception
   */
  public static void exceptionThrown(String localizedMessage, Throwable e) {
    Map<String, String> properties = new HashMap<>();
    if (e != null) {
      properties.put("exception_details", e.getClass().getName());
      properties.put("exception_stacktrace", formatSanitizedStackTrace(e));
    }

    trackAnonymousAction(permanentUserId, "Exception Thrown", properties);
  }

  private static String formatSanitizedStackTrace(Throwable e) {
    StringBuilder sb = new StringBuilder();
    for (StackTraceElement ste : e.getStackTrace()) {
      if (ste.getClassName().startsWith("app.freerouting.")) {
        sb.append(ste.getClassName())
            .append('.')
            .append(ste.getMethodName())
            .append(':')
            .append(ste.getLineNumber())
            .append('\n');
      }
    }
    return sb.toString();
  }

  /**
   * Records an API endpoint call without an explicit per-request identity.
   *
   * @param apiMethod the HTTP method and endpoint
   * @param requestBody the serialized request body
   * @param responseBody the serialized response body
   */
  public static void apiEndpointCalled(String apiMethod, String requestBody, String responseBody) {
    apiEndpointCalled(apiMethod, requestBody, responseBody, null);
  }

  /**
   * Tracks an API endpoint call, attributing it to the authenticated caller identified by {@code
   * userId}. When {@code userId} is non-null it is used as both the {@code anonymous_id} sent to
   * the analytics backend and the {@code user_id} property stored in BigQuery, so that
   * API-originated events can be correlated per caller even in headless/API-only deployments where
   * the static {@link #permanentUserId} is never set.
   */
  public static void apiEndpointCalled(
      String apiMethod, String requestBody, String responseBody, UUID userId) {
    Map<String, String> properties = new HashMap<>();
    properties.put("api_method", apiMethod);
    properties.put("api_request", requestBody);
    properties.put("api_response", responseBody);
    String environmentHost = AnalyticsRequestContext.getEnvironmentHost();
    if (environmentHost != null) {
      properties.put("environment_host", environmentHost);
    }

    // Determine the effective identity: prefer the per-request caller UUID over the
    // static permanentUserId (which is always null in headless / API-only mode).
    String effectiveUserId = userId != null ? userId.toString() : permanentUserId;

    // Inject the resolved user_id into the properties map so that it overrides the
    // null permanentUserId that trackAnonymousAction would otherwise write.
    if (effectiveUserId != null) {
      properties.put("user_id", effectiveUserId);
    }

    trackAnonymousAction(effectiveUserId, "API Endpoint Called", properties);
  }

  /**
   * Records one canonical API usage row for billing and quota analytics. Emitted by {@link
   * app.freerouting.api.ApiUsageFilter} once per HTTP request/response cycle.
   *
   * @param httpMethod the HTTP method
   * @param apiPath the request path
   * @param apiRouteNormalized the normalized API route
   * @param httpStatus the HTTP response status
   * @param durationMs the request duration in milliseconds
   * @param apiKeyHash the hashed API key, or {@code null}
   * @param profileId the profile identifier, or {@code null}
   * @param profileEmail the profile email, or {@code null}
   * @param environmentHost the environment host, or {@code null}
   * @param requestBytes the request size, or {@code null}
   * @param responseBytes the response size, or {@code null}
   * @param profileUuid the profile UUID, or {@code null}
   */
  public static void apiUsageRecorded(
      String httpMethod,
      String apiPath,
      String apiRouteNormalized,
      int httpStatus,
      long durationMs,
      String apiKeyHash,
      String profileId,
      String profileEmail,
      String environmentHost,
      Long requestBytes,
      Long responseBytes,
      UUID profileUuid) {
    Map<String, String> properties = new HashMap<>();
    properties.put("http_method", httpMethod);
    properties.put("api_path", apiPath);
    properties.put("api_route", apiRouteNormalized);
    properties.put("http_status", Integer.toString(httpStatus));
    properties.put("duration_ms", Long.toString(durationMs));
    if (apiKeyHash != null) {
      properties.put("api_key_hash", apiKeyHash);
    }
    if (profileId != null) {
      properties.put("profile_id", profileId);
    }
    if (profileEmail != null) {
      properties.put("profile_email", profileEmail);
    }
    if (environmentHost != null) {
      properties.put("environment_host", environmentHost);
    }
    if (requestBytes != null) {
      properties.put("request_bytes", Long.toString(requestBytes));
    }
    if (responseBytes != null) {
      properties.put("response_bytes", Long.toString(responseBytes));
    }

    String effectiveUserId = profileUuid != null ? profileUuid.toString() : profileId;
    if (effectiveUserId != null) {
      properties.put("user_id", effectiveUserId);
    }

    trackAnonymousAction(effectiveUserId, "API Usage", properties);
  }

  /**
   * Records a consolidated batch routing job summary upon CLI termination.
   *
   * @param jobId the routing job identifier
   * @param sessionId the routing session identifier
   * @param inputFileName the basename of the design file
   * @param exitCode the process exit code
   * @param status the terminal job status
   * @param failureReason explanation when failed, or {@code null}
   * @param netsTotal total net count, or {@code null}
   * @param netsIncomplete incomplete net count, or {@code null}
   * @param clearanceViolations clearance violations count, or {@code null}
   * @param normalizedScore normalized score, or {@code null}
   * @param totalPasses total autoroute passes completed
   * @param runtimeSeconds elapsed wall clock runtime in seconds
   * @param cpuSeconds CPU time consumed in seconds
   * @param peakHeapMb peak JVM heap memory allocated in MB
   * @param integrationTool originating EDA tool name, or {@code null}
   * @param integrationVersion originating EDA tool version, or {@code null}
   */
  public static void recordBatchJobSummary(
      String jobId,
      String sessionId,
      String inputFileName,
      int exitCode,
      JobLifecycleStatus status,
      String failureReason,
      Integer netsTotal,
      Integer netsIncomplete,
      Integer clearanceViolations,
      Float normalizedScore,
      int totalPasses,
      double runtimeSeconds,
      double cpuSeconds,
      double peakHeapMb,
      String integrationTool,
      String integrationVersion) {
    Map<String, String> properties = new HashMap<>();
    if (jobId != null) {
      properties.put("job_id", jobId);
    }
    if (sessionId != null) {
      properties.put("session_id", sessionId);
    }
    properties.put("exit_code", Integer.toString(exitCode));
    properties.put("status", status != null ? status.name() : "UNKNOWN");
    if (failureReason != null && !failureReason.isBlank()) {
      properties.put("failure_reason", failureReason);
    }
    if (netsTotal != null) {
      properties.put("nets_total", Integer.toString(netsTotal));
    }
    if (netsIncomplete != null) {
      properties.put("nets_incomplete", Integer.toString(netsIncomplete));
    }
    if (clearanceViolations != null) {
      properties.put("clearance_violations", Integer.toString(clearanceViolations));
    }
    if (normalizedScore != null) {
      properties.put("normalized_score", Float.toString(normalizedScore));
    }
    properties.put("total_passes", Integer.toString(totalPasses));
    properties.put("runtime_seconds", String.format(Locale.US, "%.2f", runtimeSeconds));
    properties.put("cpu_seconds", String.format(Locale.US, "%.2f", cpuSeconds));
    properties.put("peak_heap_mb", String.format(Locale.US, "%.1f", peakHeapMb));
    properties.put("pipeline", currentPipeline.name());
    properties.put("actor_type", currentActorType.name());
    properties.put(
        "integration_tool", integrationTool != null ? integrationTool : currentIntegrationTool);
    if (integrationVersion != null && !integrationVersion.isBlank()) {
      properties.put("integration_version", integrationVersion);
    }
    properties.put("app_version", Constants.FREEROUTING_VERSION);

    trackAnonymousAction(permanentUserId, "Batch Job Summary", properties);
  }

  /**
   * Emits a normalized job lifecycle event across GUI, CLI, API, and MCP pipelines.
   *
   * @param jobId the routing job identifier
   * @param sessionId the routing session identifier
   * @param status current lifecycle status
   * @param pipeline execution pipeline, or {@code null} to use default
   * @param actorType actor classification, or {@code null} to use default
   * @param failureReason failure explanation if failed, or {@code null}
   * @param netsTotal total net count, or {@code null}
   * @param netsIncomplete incomplete net count, or {@code null}
   * @param clearanceViolations clearance violations count, or {@code null}
   * @param normalizedScore normalized score, or {@code null}
   * @param runtimeSeconds runtime duration in seconds, or {@code null}
   * @param cpuSeconds CPU seconds used, or {@code null}
   * @param peakHeapMb peak heap memory in MB, or {@code null}
   * @param integrationTool originating EDA tool, or {@code null}
   * @param integrationVersion originating EDA tool version, or {@code null}
   * @param userId caller user identifier, or {@code null}
   */
  public static void recordJobLifecycle(
      String jobId,
      String sessionId,
      JobLifecycleStatus status,
      PipelineType pipeline,
      ActorType actorType,
      String failureReason,
      Integer netsTotal,
      Integer netsIncomplete,
      Integer clearanceViolations,
      Float normalizedScore,
      Double runtimeSeconds,
      Double cpuSeconds,
      Double peakHeapMb,
      String integrationTool,
      String integrationVersion,
      UUID userId) {
    recordJobLifecycle(
        jobId,
        sessionId,
        status,
        pipeline,
        actorType,
        failureReason,
        netsTotal,
        netsIncomplete,
        clearanceViolations,
        normalizedScore,
        runtimeSeconds,
        cpuSeconds,
        peakHeapMb,
        integrationTool,
        integrationVersion,
        userId,
        null,
        null);
  }

  /**
   * Emits a normalized job lifecycle event across GUI, CLI, API, and MCP pipelines, including API
   * key hash and input format attribution.
   *
   * @param jobId the routing job identifier
   * @param sessionId the routing session identifier
   * @param status current lifecycle status
   * @param pipeline execution pipeline, or {@code null} to use default
   * @param actorType actor classification, or {@code null} to use default
   * @param failureReason failure explanation if failed, or {@code null}
   * @param netsTotal total net count, or {@code null}
   * @param netsIncomplete incomplete net count, or {@code null}
   * @param clearanceViolations clearance violations count, or {@code null}
   * @param normalizedScore normalized score, or {@code null}
   * @param runtimeSeconds runtime duration in seconds, or {@code null}
   * @param cpuSeconds CPU seconds used, or {@code null}
   * @param peakHeapMb peak heap memory in MB, or {@code null}
   * @param integrationTool originating EDA tool, or {@code null}
   * @param integrationVersion originating EDA tool version, or {@code null}
   * @param userId caller user identifier, or {@code null}
   * @param apiKeyHash hashed API key, or {@code null}
   * @param inputFormat design file format (e.g. DSN, JSON), or {@code null}
   */
  public static void recordJobLifecycle(
      String jobId,
      String sessionId,
      JobLifecycleStatus status,
      PipelineType pipeline,
      ActorType actorType,
      String failureReason,
      Integer netsTotal,
      Integer netsIncomplete,
      Integer clearanceViolations,
      Float normalizedScore,
      Double runtimeSeconds,
      Double cpuSeconds,
      Double peakHeapMb,
      String integrationTool,
      String integrationVersion,
      UUID userId,
      String apiKeyHash,
      String inputFormat) {
    Map<String, String> properties = new HashMap<>();
    if (jobId != null) {
      properties.put("job_id", jobId);
    }
    if (sessionId != null) {
      properties.put("session_id", sessionId);
    }
    properties.put("status", status != null ? status.name() : "UNKNOWN");
    properties.put("pipeline", pipeline != null ? pipeline.name() : currentPipeline.name());
    properties.put("actor_type", actorType != null ? actorType.name() : currentActorType.name());
    if (failureReason != null && !failureReason.isBlank()) {
      properties.put("failure_reason", failureReason);
    }
    if (netsTotal != null) {
      properties.put("nets_total", Integer.toString(netsTotal));
    }
    if (netsIncomplete != null) {
      properties.put("nets_incomplete", Integer.toString(netsIncomplete));
    }
    if (clearanceViolations != null) {
      properties.put("clearance_violations", Integer.toString(clearanceViolations));
    }
    if (normalizedScore != null) {
      properties.put("normalized_score", Float.toString(normalizedScore));
    }
    if (runtimeSeconds != null) {
      properties.put("runtime_seconds", String.format(Locale.US, "%.2f", runtimeSeconds));
    }
    if (cpuSeconds != null) {
      properties.put("cpu_seconds", String.format(Locale.US, "%.2f", cpuSeconds));
    }
    if (peakHeapMb != null) {
      properties.put("peak_heap_mb", String.format(Locale.US, "%.1f", peakHeapMb));
    }
    properties.put(
        "integration_tool", integrationTool != null ? integrationTool : currentIntegrationTool);
    if (integrationVersion != null && !integrationVersion.isBlank()) {
      properties.put("integration_version", integrationVersion);
    }
    if (apiKeyHash != null && !apiKeyHash.isBlank()) {
      properties.put("api_key_hash", apiKeyHash);
    }
    if (inputFormat != null && !inputFormat.isBlank()) {
      properties.put("input_format", inputFormat);
    }
    properties.put("app_version", Constants.FREEROUTING_VERSION);

    String effectiveUserId = userId != null ? userId.toString() : permanentUserId;
    trackAnonymousAction(effectiveUserId, "Job Lifecycle", properties);
  }

  /**
   * Emits a session lifecycle event across GUI, CLI, API, and MCP pipelines.
   *
   * @param sessionId the session identifier
   * @param eventType the lifecycle action (e.g. {@code "SESSION_CREATED"}, {@code
   *     "SESSION_CLOSED"})
   * @param pipeline execution pipeline, or {@code null} to use default
   * @param actorType actor classification, or {@code null} to use default
   * @param integrationTool originating EDA tool or client
   * @param userId caller user identifier, or {@code null}
   */
  public static void recordSessionLifecycle(
      String sessionId,
      String eventType,
      PipelineType pipeline,
      ActorType actorType,
      String integrationTool,
      UUID userId) {
    recordSessionLifecycle(
        sessionId, eventType, pipeline, actorType, integrationTool, userId, null);
  }

  /**
   * Emits a session lifecycle event with API key hash attribution.
   *
   * @param sessionId the session identifier
   * @param eventType the lifecycle action (e.g. {@code "SESSION_CREATED"}, {@code
   *     "SESSION_CLOSED"})
   * @param pipeline execution pipeline, or {@code null} to use default
   * @param actorType actor classification, or {@code null} to use default
   * @param integrationTool originating EDA tool or client
   * @param userId caller user identifier, or {@code null}
   * @param apiKeyHash hashed API key, or {@code null}
   */
  public static void recordSessionLifecycle(
      String sessionId,
      String eventType,
      PipelineType pipeline,
      ActorType actorType,
      String integrationTool,
      UUID userId,
      String apiKeyHash) {
    Map<String, String> properties = new HashMap<>();
    if (sessionId != null) {
      properties.put("session_id", sessionId);
    }
    properties.put("event_type", eventType != null ? eventType : "SESSION_CREATED");
    properties.put("pipeline", pipeline != null ? pipeline.name() : currentPipeline.name());
    properties.put("actor_type", actorType != null ? actorType.name() : currentActorType.name());
    properties.put(
        "integration_tool", integrationTool != null ? integrationTool : currentIntegrationTool);
    if (apiKeyHash != null && !apiKeyHash.isBlank()) {
      properties.put("api_key_hash", apiKeyHash);
    }
    properties.put("app_version", Constants.FREEROUTING_VERSION);

    String effectiveUserId = userId != null ? userId.toString() : permanentUserId;
    trackAnonymousAction(effectiveUserId, "Session Lifecycle", properties);
  }

  /**
   * Emits a categorized, structured error event for automated alerting and diagnostics.
   *
   * @param category high-level category (e.g. {@code "PARSER"}, {@code "ROUTING"}, {@code "MCP"})
   * @param errorCode machine-readable error code (e.g. {@code "SPECCTRA_SYNTAX_ERROR"})
   * @param message concise error summary
   * @param ex the associated exception, or {@code null}
   * @param correlationId correlation ID if available, or {@code null}
   */
  public static void recordStructuredError(
      String category, String errorCode, String message, Throwable ex, String correlationId) {
    Map<String, String> properties = new HashMap<>();
    properties.put("error_category", category != null ? category : "SYSTEM");
    properties.put("error_code", errorCode != null ? errorCode : "UNKNOWN_ERROR");
    if (ex != null) {
      properties.put("exception_class", ex.getClass().getName());
      properties.put("exception_stacktrace", formatSanitizedStackTrace(ex));
    }
    if (correlationId != null && !correlationId.isBlank()) {
      properties.put("correlation_id", correlationId);
    }
    properties.put("pipeline", currentPipeline.name());
    properties.put("actor_type", currentActorType.name());
    properties.put("integration_tool", currentIntegrationTool);
    properties.put("app_version", Constants.FREEROUTING_VERSION);

    trackAnonymousAction(permanentUserId, "Error Event", properties);
  }
}
