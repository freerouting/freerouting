package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.Freerouting;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.Session;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.GlobalSettings;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
}
