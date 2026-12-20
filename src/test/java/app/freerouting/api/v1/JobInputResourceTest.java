package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.GlobalSettings;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class JobInputResourceTest {

  private JobInputResource resource;
  private UUID userId;
  private String sessionId;
  private String jobId;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    Freerouting.globalSettings.apiServerSettings.authentication.isEnabled = false;

    userId = UUID.randomUUID();
    Session session = SessionManager.getInstance().createSession(userId, "test/1.0");
    sessionId = session.id.toString();

    RoutingJob job = new RoutingJob(session.id);
    RoutingJobScheduler.getInstance().enqueueJob(job);
    jobId = job.id.toString();

    resource = new JobInputResource();
    resource.setUserIdOverride(userId);
  }

  @Test
  void enqueueRejectsMissingSessionId() {
    Response response = resource.enqueueJob("{\"name\":\"no-session\"}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void enqueueRejectsMalformedSessionId() {
    Response response = resource.enqueueJob("{\"session_id\":\"not-a-uuid\"}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void enqueueRejectsMalformedJson() {
    Response response = resource.enqueueJob("{\"session_id\":");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void enqueueAcceptsKnownSessionId() {
    Response response = resource.enqueueJob("{\"session_id\":\"" + sessionId + "\"}");
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadInputRejectsMalformedBase64() {
    String malformedPayload = "{\"data\":\"%%%not-valid-base64%%%\"}";
    Response response = resource.uploadInput(jobId, malformedPayload);
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadInputJsonRejectsEmptyPayload() {
    Response response = resource.uploadInputJson(jobId, "");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadRulesRejectsMalformedBase64() {
    String malformedPayload = "{\"data\":\"%%%not-valid-base64%%%\"}";
    Response response = resource.uploadRules(jobId, malformedPayload);
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadRulesAcceptsValidBase64() {
    String rulesContent = "(rules PCB test (snap_angle fortyfive_degree))";
    String base64 =
        java.util.Base64.getEncoder()
            .encodeToString(rulesContent.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String payload = "{\"data\":\"" + base64 + "\",\"filename\":\"test.rules\"}";
    Response response = resource.uploadRules(jobId, payload);
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());

    RoutingJob job = RoutingJobScheduler.getInstance().getJob(jobId);
    org.junit.jupiter.api.Assertions.assertNotNull(job.rules);
    assertEquals("test.rules", job.rules.getFilename());
  }

  private static final String RULES =
      "(version 1)\n"
          + "(rule hv (condition \"A.NetClass == 'HV'\") (constraint clearance (min 3mm)))\n";

  private Response uploadKiCadFile(String filename, String content) {
    String base64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
    String payload =
        filename == null
            ? "{\"data\":\"" + base64 + "\"}"
            : "{\"data\":\"" + base64 + "\",\"filename\":\"" + filename + "\"}";
    return resource.uploadKiCadFile(jobId, payload);
  }

  private RoutingJob job() {
    return RoutingJobScheduler.getInstance().getJob(jobId);
  }

  @Test
  void uploadKiCadFileReadsTheDesignRules() {
    Response response = uploadKiCadFile("board.kicad_dru", RULES);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertNotNull(job().kicadDesignRules);
    assertEquals("board.kicad_dru", job().kicadDesignRules.sourceName());
    assertEquals(1, job().kicadDesignRules.rules().size());
  }

  @Test
  void uploadKiCadFileNeedsAFileNameThatSaysWhichFile() {
    Response withoutName = uploadKiCadFile(null, RULES);
    Response otherFile = uploadKiCadFile("board.rules", RULES);
    Response rootSlash = uploadKiCadFile("/", RULES);

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), withoutName.getStatus());
    assertTrue(withoutName.getEntity().toString().contains("filename"));
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), otherFile.getStatus());
    assertTrue(otherFile.getEntity().toString().contains(".kicad_dru"));
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), rootSlash.getStatus());
    assertTrue(rootSlash.getEntity().toString().contains(".kicad_dru"));
    assertNull(job().kicadDesignRules);
  }

  @Test
  void uploadKiCadFileRefusesAFileItCannotReadAndKeepsThePreviousOne() {
    assertEquals(
        Response.Status.OK.getStatusCode(), uploadKiCadFile("board.kicad_dru", RULES).getStatus());

    Response unreadable = uploadKiCadFile("other.kicad_dru", "(rule unterminated");

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), unreadable.getStatus());
    assertTrue(
        unreadable
            .getEntity()
            .toString()
            .contains("Couldn't read the KiCad file 'other.kicad_dru'"),
        unreadable.getEntity().toString());
    assertEquals("board.kicad_dru", job().kicadDesignRules.sourceName());
    assertEquals(
        Response.Status.BAD_REQUEST.getStatusCode(),
        uploadKiCadFile("board.kicad_pro", "[]").getStatus());
    assertNull(job().kicadProject);
  }

  @Test
  void theKiCadProjectWinsOverTheBoardDefaultsInEitherOrder() {
    String project = "{\"board\":{\"design_settings\":{\"rules\":{\"min_track_width\":0.2}}}}";
    String board = "(kicad_pcb (version 20240108))";

    assertEquals(
        Response.Status.OK.getStatusCode(), uploadKiCadFile("board.kicad_pcb", board).getStatus());
    assertEquals("board.kicad_pcb", job().kicadProject.sourceName());
    assertEquals(
        Response.Status.OK.getStatusCode(),
        uploadKiCadFile("board.kicad_pro", project).getStatus());
    assertEquals("board.kicad_pro", job().kicadProject.sourceName());
    assertEquals(
        Response.Status.OK.getStatusCode(), uploadKiCadFile("board.kicad_pcb", board).getStatus());

    assertEquals("board.kicad_pro", job().kicadProject.sourceName());
    assertEquals(200.0, job().kicadProject.minTrackWidthUm(), 1e-9);
    assertNotNull(job().kicadBoardZones);
    assertNotNull(job().kicadBoardDrawings);
    assertNotNull(job().kicadCourtyards);
  }

  @Test
  void uploadKiCadFileRefusesAStartedJob() {
    job().state = RoutingJobState.RUNNING;

    Response response = uploadKiCadFile("board.kicad_dru", RULES);

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertNull(job().kicadDesignRules);
  }

  @Test
  void changeSettingsRejectsWrongValueType() {
    Response response = resource.changeSettings(jobId, "{\"hole_clearance_um\":\"abc\"}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void changeSettingsRejectsMalformedJson() {
    Response response = resource.changeSettings(jobId, "{");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadInputRejectsWrongFieldType() {
    Response response = resource.uploadInput(jobId, "{\"data\":{}}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadInputRejectsMalformedJson() {
    Response response = resource.uploadInput(jobId, "{");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadRulesRejectsWrongTopLevelType() {
    Response response = resource.uploadRules(jobId, "[1,2]");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void uploadRulesRejectsMalformedJson() {
    Response response = resource.uploadRules(jobId, "{");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  static Stream<String> notQueuedEndpoints() {
    return Stream.of(
        "changeSettings", "uploadInput", "uploadRules", "uploadKiCadFile", "uploadInputJson");
  }

  @ParameterizedTest
  @MethodSource("notQueuedEndpoints")
  void cancelledJobNamesItsStateAcrossAllEndpoints(String endpoint) {
    RoutingJobScheduler.getInstance().cancelJob(job());
    assertEquals(RoutingJobState.CANCELLED, job().state);

    Response response =
        switch (endpoint) {
          case "changeSettings" -> resource.changeSettings(jobId, "{}");
          case "uploadInput" -> resource.uploadInput(jobId, "{}");
          case "uploadRules" -> resource.uploadRules(jobId, "{}");
          case "uploadKiCadFile" -> resource.uploadKiCadFile(jobId, "{}");
          case "uploadInputJson" -> resource.uploadInputJson(jobId, "{}");
          default -> throw new IllegalArgumentException("Unknown endpoint: " + endpoint);
        };

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    String body = response.getEntity().toString();
    assertTrue(body.contains("CANCELLED"), body);
    assertFalse(body.contains("already started"), body);
  }
}
