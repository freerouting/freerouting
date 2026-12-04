package app.freerouting.api;

import static app.freerouting.api.EmbeddedServerTestSupport.stopServerGracefully;
import static app.freerouting.api.EmbeddedServerTestSupport.waitForApiServerReady;
import static app.freerouting.api.EmbeddedServerTestSupport.waitForServerStarted;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.freerouting.Freerouting;
import app.freerouting.TestFixtures;
import app.freerouting.api.security.ApiKeyValidationService;
import app.freerouting.core.RoutingJob;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.settings.ApiServerSettings;
import app.freerouting.settings.GlobalSettings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Base64;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The KiCad files that go with a DSN design (.kicad_dru, .kicad_pro, .kicad_pcb) can be given to a
 * job of the REST API, as {@code -de} gives them to the command line, and the board of the job is
 * loaded with them.
 */
@Tag("serial")
class ApiKiCadFilesTest {

  private static final long BOARD_TIMEOUT_MS = 60_000;
  private static final String TEST_USER_ID = "00000000-0000-0000-0000-000000000001";

  private Server server;
  private URI baseUri;
  private HttpClient httpClient;

  @BeforeEach
  void setUp() throws Exception {
    ApiKeyValidationService.resetForTesting();
    Freerouting.globalSettings = new GlobalSettings();

    ApiServerSettings settings = new ApiServerSettings();
    settings.isEnabled = true;
    settings.isHttpAllowed = true;
    settings.endpoints = new String[] {"http://127.0.0.1:0"};
    settings.corsOrigins = null;
    settings.authentication.isEnabled = false;
    Freerouting.globalSettings.apiServerSettings.authentication.isEnabled = false;

    server = Freerouting.initializeAPI(settings);
    waitForServerStarted(server);
    int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    baseUri = URI.create("http://127.0.0.1:" + port);
    httpClient = HttpClient.newHttpClient();
    waitForApiServerReady(baseUri);
  }

  @AfterEach
  void tearDown() throws Exception {
    stopServerGracefully(server);
    ApiKeyValidationService.resetForTesting();
  }

  /**
   * Issue110-RelayModule.kicad_dru sets 3 mm between the HighVoltage class and the rest of the
   * board, where the DSN says 2 mm: the translation splits HighVoltage. Without the upload, the
   * same job keeps the classes of the DSN.
   */
  @Test
  void theBoardOfAnApiJobIsLoadedWithTheUploadedKiCadDesignRules() throws Exception {
    RoutingJob withRules = loadBoard("Issue110-RelayModule.dsn", "Issue110-RelayModule.kicad_dru");
    RoutingJob withoutRules = loadBoard("Issue110-RelayModule.dsn", null);

    assertNotNull(withRules.kicadDesignRules);
    assertNotNull(
        withRules.board.rules.netClasses.get("HighVoltage_2"),
        "the uploaded .kicad_dru must split HighVoltage");
    assertNull(withoutRules.board.rules.netClasses.get("HighVoltage_2"));
  }

  /**
   * The .kicad_pro of Issue508-DAC2020_bm07-kicad10 sets a minimum track width of 0.2 mm, which the
   * DSN does not carry: as with -de, it becomes the default neck width of the job.
   */
  @Test
  void theSettingsOfAnApiJobTakeTheUploadedKiCadProject() throws Exception {
    RoutingJob withProject =
        loadBoard("Issue508-DAC2020_bm07-kicad10.dsn", "Issue508-DAC2020_bm07-kicad10.kicad_pro");
    RoutingJob withoutProject = loadBoard("Issue508-DAC2020_bm07-kicad10.dsn", null);

    assertEquals(200.0, withProject.routerSettings.neckWidthUm, 1e-9);
    assertNotEquals(200.0, withoutProject.routerSettings.neckWidthUm);
  }

  /**
   * Runs a job through the REST API with the design and, if not null, a KiCad file, until its board
   * is loaded, then cancels it.
   */
  private RoutingJob loadBoard(String design, String kicadFile) throws Exception {
    JsonObject session = send("POST", "/v1/sessions/create", null);
    JsonObject enqueued =
        send(
            "POST",
            "/v1/jobs/enqueue",
            "{\"session_id\":\"" + session.get("id").getAsString() + "\"}");
    String jobId = enqueued.get("id").getAsString();
    send(
        "POST",
        "/v1/jobs/" + jobId + "/settings",
        "{\"autorouter\":{\"max_passes\":1},\"optimizer\":{\"enabled\":false},"
            + "\"job_timeout\":\"00:01:00\"}");
    send("POST", "/v1/jobs/" + jobId + "/input", payload(design));
    if (kicadFile != null) {
      send("POST", "/v1/jobs/" + jobId + "/kicad", payload(kicadFile));
    }
    send("PUT", "/v1/jobs/" + jobId + "/start", null);

    RoutingJob job = RoutingJobScheduler.getInstance().getJob(jobId);
    long deadline = System.currentTimeMillis() + BOARD_TIMEOUT_MS;
    while (job.board == null && !job.state.isTerminal()) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("the board of the job was not loaded in time");
      }
      Thread.sleep(50);
    }
    assertNotNull(job.board, "the job ended without a board: " + job.state);
    RoutingJobScheduler.getInstance().cancelJob(job);
    return job;
  }

  private static String payload(String fixture) throws Exception {
    byte[] content = Files.readAllBytes(TestFixtures.resolvePath(fixture));
    JsonObject payload = new JsonObject();
    payload.addProperty("data", Base64.getEncoder().encodeToString(content));
    payload.addProperty("filename", fixture);
    return payload.toString();
  }

  private JsonObject send(String method, String path, String body) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(baseUri.resolve(path))
            .header("Freerouting-Profile-ID", TEST_USER_ID)
            .header("Freerouting-Environment-Host", "test/1.0")
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .timeout(Duration.ofSeconds(30))
            .build();
    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), method + " " + path + ": " + response.body());
    return JsonParser.parseString(response.body()).getAsJsonObject();
  }
}
