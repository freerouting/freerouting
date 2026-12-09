package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.Freerouting;
import app.freerouting.settings.GlobalSettings;
import com.google.gson.JsonParser;
import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** An unknown job or session ID gets a 404 whose body says what wasn't found. */
class NotFoundResponseTest {

  private static final String UNKNOWN = UUID.randomUUID().toString();

  private final UUID userId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    Freerouting.globalSettings.apiServerSettings.authentication.isEnabled = false;
  }

  private static void assertNotFound(String expectedError, Map<String, Supplier<Response>> calls) {
    assertAll(
        calls.entrySet().stream()
            .map(
                call ->
                    () -> {
                      Response response = call.getValue().get();
                      assertEquals(404, response.getStatus(), call.getKey());
                      String error =
                          JsonParser.parseString(response.getEntity().toString())
                              .getAsJsonObject()
                              .get("error")
                              .getAsString();
                      assertEquals(expectedError, error, call.getKey());
                    }));
  }

  @Test
  void unknownJobIdNamesTheJob() {
    JobProgressResource progress = new JobProgressResource();
    progress.setUserIdOverride(userId);
    JobInputResource input = new JobInputResource();
    input.setUserIdOverride(userId);
    JobOutputResource output = new JobOutputResource();
    output.setUserIdOverride(userId);

    assertNotFound(
        "Job not found.",
        Map.ofEntries(
            Map.entry("getJob", () -> progress.getJob(UNKNOWN, false)),
            Map.entry("startJob", () -> progress.startJob(UNKNOWN)),
            Map.entry("cancelJob", () -> progress.cancelJob(UNKNOWN)),
            Map.entry("logs", () -> progress.logs(UNKNOWN)),
            Map.entry("changeSettings", () -> input.changeSettings(UNKNOWN, "{}")),
            Map.entry("getEffectiveSettings", () -> input.getEffectiveSettings(UNKNOWN)),
            Map.entry("uploadInput", () -> input.uploadInput(UNKNOWN, "{}")),
            Map.entry("uploadRules", () -> input.uploadRules(UNKNOWN, "{}")),
            Map.entry("uploadKiCadFile", () -> input.uploadKiCadFile(UNKNOWN, "{}")),
            Map.entry("uploadInputJson", () -> input.uploadInputJson(UNKNOWN, "{}")),
            Map.entry("downloadOutput", () -> output.downloadOutput(UNKNOWN)),
            Map.entry("downloadOutputJson", () -> output.downloadOutputJson(UNKNOWN)),
            Map.entry("getDrcReport", () -> output.getDrcReport(UNKNOWN, false)),
            Map.entry("getDrcSummary", () -> output.getDrcSummary(UNKNOWN))));
  }

  @Test
  void unknownSessionIdNamesTheSession() {
    SessionControllerV1 sessions = new SessionControllerV1();
    sessions.setUserIdOverride(userId);

    assertNotFound(
        "Session not found.",
        Map.of(
            "getSession", () -> sessions.getSession(UNKNOWN),
            "logs", () -> sessions.logs(UNKNOWN)));
  }
}
