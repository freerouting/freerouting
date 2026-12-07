package app.freerouting.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.analytics.dto.Properties;
import app.freerouting.analytics.dto.Traits;
import app.freerouting.analytics.model.JobLifecycleStatus;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.startup.AnalyticsBootstrap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FRTelemetryPrivacyAndOfflineTest {

  private static class RecordingAnalyticsClient implements AnalyticsClient {
    record TrackCall(String userId, String anonymousId, String event, Properties properties) {}

    record IdentifyCall(String userId, String anonymousId, Traits traits) {}

    final List<TrackCall> tracks = new ArrayList<>();
    final List<IdentifyCall> identifies = new ArrayList<>();
    boolean enabled = true;

    @Override
    public void identify(String userId, String anonymousId, Traits traits) {
      if (enabled) {
        identifies.add(new IdentifyCall(userId, anonymousId, traits));
      }
    }

    @Override
    public void track(String userId, String anonymousId, String event, Properties properties) {
      if (enabled) {
        tracks.add(new TrackCall(userId, anonymousId, event, properties));
      }
    }

    @Override
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  @AfterEach
  void resetTelemetryState() throws Exception {
    setAnalyticsClient(null);
    FRTelemetry.setGlobalSettings(null);
    FRTelemetry.setUserId(null, null);
  }

  private static void setAnalyticsClient(AnalyticsClient client) throws Exception {
    Field f = FRTelemetry.class.getDeclaredField("analytics");
    f.setAccessible(true);
    f.set(null, client);
  }

  @Test
  void defaultsMatchPrivacyPolicy() {
    GlobalSettings gs = new GlobalSettings();
    assertTrue(gs.usageAndDiagnosticData.basicTelemetry);
    assertFalse(gs.usageAndDiagnosticData.extendedTelemetry);
    assertFalse(gs.featureFlags.offlineMode);
    assertFalse(Boolean.TRUE.equals(gs.userProfileSettings.isContactAllowed));
  }

  @Test
  void basicTelemetryIsAnonymousAndSanitized() throws Exception {
    RecordingAnalyticsClient recorder = new RecordingAnalyticsClient();
    setAnalyticsClient(recorder);

    GlobalSettings gs = new GlobalSettings();
    gs.usageAndDiagnosticData.basicTelemetry = true;
    gs.usageAndDiagnosticData.extendedTelemetry = false;
    gs.logging.file.location = "/home/alice/secret/freerouting.log";
    FRTelemetry.setGlobalSettings(gs);
    FRTelemetry.setUserId("profile-uuid-123", "alice@example.com");

    FRTelemetry.identify();
    assertTrue(recorder.identifies.isEmpty(), "Basic telemetry must not emit identify()");

    FRTelemetry.appStarted(
        "2.6.0",
        "2026-12-07",
        "-de /home/alice/secret_board.dsn",
        "Linux",
        "amd64",
        "6.8",
        "25",
        "Eclipse",
        Locale.US,
        Locale.US,
        8,
        4096,
        100,
        "KiCad",
        0,
        0,
        0);
    FRTelemetry.boardLoaded("KiCad", "9.0", 4, 120, 80);
    FRTelemetry.autorouterStarted();
    FRTelemetry.recordBatchJobSummary(
        "job-1",
        "sess-1",
        "secret_board.dsn",
        0,
        JobLifecycleStatus.SUCCEEDED,
        null,
        80,
        0,
        0,
        99.5f,
        5,
        1.2,
        1.0,
        256.0,
        "KiCad",
        "9.0");

    assertEquals(4, recorder.tracks.size());

    RecordingAnalyticsClient.TrackCall started = recorder.tracks.get(0);
    assertNull(started.anonymousId());
    assertNull(started.properties().get("user_id"));
    assertNull(started.properties().get("user_email"));
    assertNull(started.properties().get("command_line_arguments"));

    RecordingAnalyticsClient.TrackCall board = recorder.tracks.get(1);
    assertEquals("KiCad", board.properties().get("cad_host_name"));
    assertNull(board.properties().get("host_name"));

    RecordingAnalyticsClient.TrackCall router = recorder.tracks.get(2);
    String settingsJson = router.properties().get("settings");
    assertNotNull(settingsJson);
    assertFalse(settingsJson.contains("/home/alice"));
    assertFalse(settingsJson.contains("alice@example.com"));

    RecordingAnalyticsClient.TrackCall summary = recorder.tracks.get(3);
    assertNull(summary.properties().get("input_file_name"));
  }

  @Test
  void extendedTelemetryIncludesProfileIdWhenOptedIn() throws Exception {
    RecordingAnalyticsClient recorder = new RecordingAnalyticsClient();
    setAnalyticsClient(recorder);

    GlobalSettings gs = new GlobalSettings();
    gs.usageAndDiagnosticData.basicTelemetry = true;
    gs.usageAndDiagnosticData.extendedTelemetry = true;
    FRTelemetry.setGlobalSettings(gs);
    FRTelemetry.setUserId("profile-uuid-123", "");

    FRTelemetry.identify();
    assertEquals(1, recorder.identifies.size());
    assertEquals("profile-uuid-123", recorder.identifies.get(0).anonymousId());

    FRTelemetry.boardLoaded("KiCad", "9.0", 2, 10, 5);
    assertEquals(1, recorder.tracks.size());
    assertEquals("profile-uuid-123", recorder.tracks.get(0).anonymousId());
    assertEquals("profile-uuid-123", recorder.tracks.get(0).properties().get("user_id"));
  }

  @Test
  void offlineModePreventsAnalyticsInitialization() throws Exception {
    setAnalyticsClient(null);
    GlobalSettings gs = new GlobalSettings();
    gs.featureFlags.offlineMode = true;
    gs.usageAndDiagnosticData.basicTelemetry = true;

    AnalyticsBootstrap.initialize(
        gs, new String[] {"--feature_flags.offline_mode=true"}, false, 0, 0, 0);

    Field f = FRTelemetry.class.getDeclaredField("analytics");
    f.setAccessible(true);
    assertNull(f.get(null), "Offline mode must not instantiate an analytics client");
  }
}
