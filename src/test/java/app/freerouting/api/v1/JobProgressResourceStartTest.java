package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.util.gson.GsonProvider;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobProgressResourceStartTest {

  private JobProgressResource resource;
  private RoutingJob job;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    Freerouting.globalSettings.apiServerSettings.authentication.isEnabled = false;

    UUID userId = UUID.randomUUID();
    Session session = SessionManager.getInstance().createSession(userId, "test/1.0");

    job = new RoutingJob(session.id);
    RoutingJobScheduler.getInstance().enqueueJob(job);

    resource = new JobProgressResource();
    resource.setUserIdOverride(userId);
  }

  @AfterEach
  void tearDown() {
    if (job != null) {
      RoutingJobScheduler scheduler = RoutingJobScheduler.getInstance();
      scheduler.cancelJob(job);
      synchronized (scheduler.jobs) {
        scheduler.jobs.remove(job);
      }
    }
  }

  @Test
  void startWithoutInputIsRejected() {
    Response response = resource.startJob(job.id.toString());

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertTrue(response.getEntity().toString().contains("no valid input"));
    assertEquals(RoutingJobState.QUEUED, job.state);
  }

  @Test
  void startWithUnrecognizedInputIsRejected() {
    assertFalse(job.setInput("hello".getBytes(StandardCharsets.UTF_8)));

    Response response = resource.startJob(job.id.toString());

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertEquals(RoutingJobState.QUEUED, job.state);
  }

  @Test
  void startWithUnsupportedRecognizedFormatIsRejected() {
    assertTrue(job.setInput("(session test)".getBytes(StandardCharsets.UTF_8)));

    Response response = resource.startJob(job.id.toString());

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertTrue(response.getEntity().toString().contains("no valid input"));
    assertEquals(RoutingJobState.QUEUED, job.state);
  }

  @Test
  void startOfCancelledJobNamesItsState() {
    RoutingJobScheduler.getInstance().cancelJob(job);
    assertEquals(RoutingJobState.CANCELLED, job.state);

    Response response = resource.startJob(job.id.toString());

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    String body = response.getEntity().toString();
    assertTrue(body.contains("CANCELLED"), body);
    assertFalse(body.contains("already started"), body);
  }

  @Test
  void startWithInputIsAccepted() {
    assertTrue(job.setInput("(pcb test)".getBytes(StandardCharsets.UTF_8)));

    Response response = resource.startJob(job.id.toString());

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    RoutingJob returnedJob =
        GsonProvider.GSON.fromJson(response.getEntity().toString(), RoutingJob.class);
    assertEquals(RoutingJobState.READY_TO_START, returnedJob.state);
  }
}
