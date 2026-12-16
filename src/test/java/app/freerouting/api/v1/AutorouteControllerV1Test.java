package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.api.dto.AutorouteRequest;
import app.freerouting.api.dto.AutorouteResponse;
import app.freerouting.core.RoutingJob;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AutorouteControllerV1Test extends RoutingFixtureTest {

  private AutorouteControllerV1 controller;

  @BeforeEach
  protected void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    Freerouting.globalSettings.apiServerSettings.authentication.isEnabled = false;
    controller = new AutorouteControllerV1();
    controller.setUserIdOverride(UUID.randomUUID());
  }

  @Test
  void testAutorouteRejectsMissingPayload() {
    Response response = controller.autoroute(null);
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void testAutorouteRejectsMissingFileContent() {
    AutorouteRequest req = new AutorouteRequest();
    Response response = controller.autoroute(req);
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void testAutorouteExecutesSuccessfully() throws Exception {
    RoutingJob sampleJob = getRoutingJob("Issue508-DAC2020_bm01.dsn");
    assertNotNull(sampleJob);
    byte[] dsnBytes = sampleJob.input.getData().readAllBytes();
    String dsnContent = new String(dsnBytes, StandardCharsets.UTF_8);

    AutorouteRequest req = new AutorouteRequest();
    req.fileContent = dsnContent;
    req.outputFormats = List.of("SES", "DRC_SUMMARY");
    req.timeoutSeconds = 60;
    req.routerSettings = new RouterSettings();
    req.routerSettings.autorouter.maxPasses = 1;
    req.routerSettings.autorouter.maxItems = 10;

    Response response = controller.autoroute(req);
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertNotNull(response.getEntity());
    String json = response.getEntity().toString();
    assertTrue(json.contains("\"job_id\"") || json.contains("\"jobId\""));
    assertTrue(json.contains("\"outputs\""));
  }

  @Test
  void testAutoroutePopulatesUnroutedNetFailuresOnUnroutableBoard() {
    String unroutableDsn =
        """
        (pcb api_unroutable_barrier
          (resolution um 10) (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0)))
            (boundary (path pcb 0 0 0 20000 0 20000 -10000 0 -10000 0 0))
            (keepout "" (rect F.Cu 9000 -10000 11000 0))
            (rule (width 250) (clearance 200)))
          (placement
            (component Pad800
              (place A 2000 -3000 front 0)
              (place B 18000 -3000 front 0)
              (place C 2000 -7000 front 0)
              (place D 18000 -7000 front 0)))
          (library
            (image Pad800 (pin Smd800 1 0 0))
            (padstack Smd800 (shape (rect F.Cu -400 -400 400 400)) (attach off)))
          (network
            (net Z_NET (pins A-1 B-1))
            (net A_NET (pins C-1 D-1))
            (class default Z_NET A_NET (rule (width 250) (clearance 200)))))
        """;

    AutorouteRequest req = new AutorouteRequest();
    req.fileContent = unroutableDsn;
    req.outputFormats = List.of("SES");
    req.timeoutSeconds = 60;
    req.routerSettings = new RouterSettings();
    req.routerSettings.autorouter.maxPasses = 2;
    req.routerSettings.optimizer.enabled = false;

    Response response = controller.autoroute(req);
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    String json = response.getEntity().toString();

    JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    assertTrue(root.get("unrouted_connections").getAsInt() > 0);
    assertTrue(root.has("unrouted_net_failures"));
    JsonArray failures = root.getAsJsonArray("unrouted_net_failures");
    assertEquals(2, failures.size());
    assertEquals("A_NET", failures.get(0).getAsJsonObject().get("net_name").getAsString());
    assertEquals("Z_NET", failures.get(1).getAsJsonObject().get("net_name").getAsString());

    AutorouteResponse parsed = GsonProvider.GSON.fromJson(json, AutorouteResponse.class);
    assertNotNull(parsed.unroutedNetFailures);
    assertEquals(2, parsed.unroutedNetFailures.size());
    assertNotNull(parsed.unroutedNetFailures.get(0).failureType);
    assertNotNull(parsed.unroutedNetFailures.get(0).category);
  }
}
