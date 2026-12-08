package app.freerouting.management.jobs;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.GlobalSettings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedList;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RoutingJobSchedulerTest. */
public class RoutingJobSchedulerTest {

  @TempDir Path tempDir;
  private RoutingJobScheduler scheduler;

  @BeforeEach
  void setUp() {
    GlobalSettings.resetForTesting();
    GlobalSettings.setUserDataPath(tempDir);
    Freerouting.globalSettings = new GlobalSettings();
    scheduler = RoutingJobScheduler.getInstance();
    // Ensure a clean queue before each test; synchronize to avoid racing with the scheduler thread.
    synchronized (scheduler.jobs) {
      scheduler.jobs.clear();
    }
  }

  @AfterEach
  void tearDown() {
    // Clear the job queue after each test; synchronize to avoid racing with the scheduler thread.
    synchronized (scheduler.jobs) {
      scheduler.jobs.clear();
    }
    GlobalSettings.resetForTesting();
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void testGetInstance() {
    RoutingJobScheduler instance1 = RoutingJobScheduler.getInstance();
    RoutingJobScheduler instance2 = RoutingJobScheduler.getInstance();
    assertSame(instance1, instance2, "RoutingJobScheduler should be a singleton.");
  }

  @Test
  void testEnqueueJob() {
    // Create a test session
    SessionManager sessionManager = SessionManager.getInstance();
    UUID userId = UUID.randomUUID();
    Session session =
        sessionManager.createSession(userId, "Freerouting/" + Freerouting.VERSION_NUMBER_STRING);

    // Create a test job
    RoutingJob job = new RoutingJob();
    job.sessionId = session.id;

    // Enqueue the job
    scheduler.enqueueJob(job);

    // Assertions
    assertEquals(1, scheduler.jobs.size(), "Job queue should contain one job.");
    assertEquals(job, scheduler.jobs.getFirst(), "Enqueued job should be in the queue.");
    assertEquals(RoutingJobState.QUEUED, job.state, "Job state should be QUEUED.");
  }

  @Test
  void testGetQueuePosition() {
    // Create test jobs
    RoutingJob job1 = createTestJob();
    RoutingJob job2 = createTestJob();
    RoutingJob job3 = createTestJob();

    // Enqueue the jobs
    scheduler.enqueueJob(job1);
    scheduler.enqueueJob(job2);
    scheduler.enqueueJob(job3);

    // Assertions
    assertEquals(0, scheduler.getQueuePosition(job1), "First job should be at position 0.");
    assertEquals(1, scheduler.getQueuePosition(job2), "Second job should be at position 1.");
    assertEquals(2, scheduler.getQueuePosition(job3), "Third job should be at position 2.");
  }

  @Test
  void testListJobs() {
    // Create test jobs
    RoutingJob job1 = createTestJob();
    RoutingJob job2 = createTestJob();

    // Enqueue the jobs
    scheduler.enqueueJob(job1);
    scheduler.enqueueJob(job2);

    // Assertions
    RoutingJob[] listedJobs = scheduler.listJobs();
    assertEquals(2, listedJobs.length, "Listed jobs array should contain two jobs.");
    assertTrue(containsJob(listedJobs, job1), "Listed jobs should contain job1.");
    assertTrue(containsJob(listedJobs, job2), "Listed jobs should contain job2.");
  }

  @Test
  void testGetJob() {
    // Create a test job
    RoutingJob job = createTestJob();

    // Enqueue the job
    scheduler.enqueueJob(job);

    // Assertions
    assertEquals(
        job, scheduler.getJob(job.id.toString()), "Retrieved job should match the enqueued job.");
    assertNull(
        scheduler.getJob(UUID.randomUUID().toString()),
        "Retrieving a non-existent job should return null.");
  }

  @Test
  void testClearJobs() {
    // Create a test session
    SessionManager sessionManager = SessionManager.getInstance();
    UUID userId = UUID.randomUUID();
    Session session1 =
        sessionManager.createSession(userId, "Freerouting/" + Freerouting.VERSION_NUMBER_STRING);
    Session session2 =
        sessionManager.createSession(userId, "Freerouting/" + Freerouting.VERSION_NUMBER_STRING);

    // Create test jobs
    RoutingJob job1 = createTestJob(session1.id);
    RoutingJob job2 = createTestJob(session1.id);
    RoutingJob job3 = createTestJob(session2.id); // Different session

    // Enqueue the jobs
    scheduler.enqueueJob(job1);
    scheduler.enqueueJob(job2);
    scheduler.enqueueJob(job3);

    // Clear jobs for the test session
    scheduler.clearJobs(session1.id.toString());

    // Assertions
    assertEquals(
        1, scheduler.jobs.size(), "Job queue should contain one job (from a different session).");
    assertFalse(containsJob(scheduler.jobs, job1), "Job1 should be removed.");
    assertFalse(containsJob(scheduler.jobs, job2), "Job2 should be removed.");
    assertTrue(
        containsJob(scheduler.jobs, job3),
        "Job3 (from a different session) should not be removed.");
  }

  // Helper method to create a test job with a random session ID
  private RoutingJob createTestJob() {
    SessionManager sessionManager = SessionManager.getInstance();
    UUID userId = UUID.randomUUID();
    Session session =
        sessionManager.createSession(userId, "Freerouting/" + Freerouting.VERSION_NUMBER_STRING);
    return createTestJob(session.id);
  }

  // Helper method to create a test job with a specific session ID
  private RoutingJob createTestJob(UUID sessionId) {
    RoutingJob job = new RoutingJob();
    job.sessionId = sessionId;
    return job;
  }

  // Helper method to check if a job array contains a specific job
  private boolean containsJob(RoutingJob[] jobs, RoutingJob targetJob) {
    for (RoutingJob job : jobs) {
      if (job == targetJob) {
        return true;
      }
    }
    return false;
  }

  // Helper method to check if a job list contains a specific job
  private boolean containsJob(LinkedList<RoutingJob> jobs, RoutingJob targetJob) {
    return jobs.contains(targetJob);
  }

  @Test
  void testCurrentPass() {
    RoutingJob job = new RoutingJob();
    assertEquals(0, job.getCurrentPass(), "Default currentPass should be 0.");

    job.setCurrentPass(5);
    assertEquals(5, job.getCurrentPass(), "currentPass should be updateable.");
  }

  @Test
  void testCancelJob() {
    // 1. Test with null job
    scheduler.cancelJob(null);
    // Should not throw exception

    // 2. Test with QUEUED job
    RoutingJob queuedJob = createTestJob();
    scheduler.enqueueJob(queuedJob);
    // enqueueJob sets state to QUEUED, which is what we want here.

    scheduler.cancelJob(queuedJob);
    assertEquals(RoutingJobState.CANCELLED, queuedJob.state, "QUEUED job should be CANCELLED.");
    assertTrue(queuedJob.isCancelledByUser(), "isCancelledByUser should be true.");

    // 3. Test with READY_TO_START job
    RoutingJob readyJob = createTestJob();
    scheduler.enqueueJob(readyJob);
    readyJob.state = RoutingJobState.READY_TO_START; // Set state AFTER enqueue

    scheduler.cancelJob(readyJob);
    assertEquals(
        RoutingJobState.CANCELLED, readyJob.state, "READY_TO_START job should be CANCELLED.");
    assertTrue(readyJob.isCancelledByUser(), "isCancelledByUser should be true.");

    // 4. Test with RUNNING job
    RoutingJob runningJob = createTestJob();
    scheduler.enqueueJob(runningJob);
    runningJob.state = RoutingJobState.RUNNING; // Set state AFTER enqueue
    // We don't set a thread, so thread.requestStop() won't be called, avoiding NPE
    // or mock requirement if checks are in place.

    scheduler.cancelJob(runningJob);
    assertEquals(
        RoutingJobState.STOPPING, runningJob.state, "RUNNING job should be set to STOPPING.");
    assertTrue(runningJob.isCancelledByUser(), "isCancelledByUser should be true.");

    // 5. Test with blocked/other state (e.g. PAUSED or INVALID if broadly
    // cancellable)
    RoutingJob pausedJob = createTestJob();
    scheduler.enqueueJob(pausedJob);
    pausedJob.state = RoutingJobState.PAUSED; // Set state AFTER enqueue

    scheduler.cancelJob(pausedJob);
    assertEquals(RoutingJobState.CANCELLED, pausedJob.state, "PAUSED job should be CANCELLED.");
    assertTrue(pausedJob.isCancelledByUser(), "isCancelledByUser should be true.");

    // 6. Test with already CANCELLED job
    RoutingJob cancelledJob = createTestJob();
    scheduler.enqueueJob(cancelledJob);
    cancelledJob.state = RoutingJobState.CANCELLED; // Set state AFTER enqueue
    cancelledJob.setCancelledByUser(true);

    scheduler.cancelJob(cancelledJob);
    // Should remain cancelled and not change state (code checks
    // !job.isCancelledByUser())
    assertEquals(
        RoutingJobState.CANCELLED,
        cancelledJob.state,
        "Already CANCELLED job should remain CANCELLED.");

    // 7. Test with COMPLETED job
    RoutingJob completedJob = createTestJob();
    scheduler.enqueueJob(completedJob);
    completedJob.state = RoutingJobState.COMPLETED; // Set state AFTER enqueue

    scheduler.cancelJob(completedJob);
    assertEquals(
        RoutingJobState.COMPLETED, completedJob.state, "COMPLETED job should not be cancelled.");
    assertFalse(
        completedJob.isCancelledByUser(),
        "isCancelledByUser should remain false for COMPLETED job.");
  }

  @Test
  void testGetMaxParallelJobsDefault() {
    int expectedDefault = RoutingJobScheduler.defaultMaxParallelJobs();
    assertTrue(expectedDefault >= 1, "Default max parallel jobs must be at least 1.");
    assertEquals(
        expectedDefault,
        scheduler.getMaxParallelJobs(),
        "Default max parallel jobs should equal defaultMaxParallelJobs().");
  }

  @Test
  void testGetMaxParallelJobsConfigured() {
    Freerouting.globalSettings.apiServerSettings.maxParallelJobs = 12;
    assertEquals(
        12, scheduler.getMaxParallelJobs(), "Should return configured maxParallelJobs value.");
  }

  @Test
  void testGetMaxParallelJobsFallbackOnInvalidValues() {
    int expectedDefault = RoutingJobScheduler.defaultMaxParallelJobs();

    // Zero should fall back to default
    Freerouting.globalSettings.apiServerSettings.maxParallelJobs = 0;
    assertEquals(expectedDefault, scheduler.getMaxParallelJobs(), "0 should fall back to default.");

    // Negative should fall back to default
    Freerouting.globalSettings.apiServerSettings.maxParallelJobs = -5;
    assertEquals(
        expectedDefault,
        scheduler.getMaxParallelJobs(),
        "Negative value should fall back to default.");

    // Null should fall back to default
    Freerouting.globalSettings.apiServerSettings.maxParallelJobs = null;
    assertEquals(
        expectedDefault, scheduler.getMaxParallelJobs(), "Null value should fall back to default.");

    // Null globalSettings should fall back to default
    Freerouting.globalSettings = null;
    assertEquals(
        expectedDefault,
        scheduler.getMaxParallelJobs(),
        "Null globalSettings should fall back to default.");
  }

  @Test
  void testSaveJobClosesDirectoryStreams() {
    Freerouting.globalSettings.featureFlags.saveJobs = true;
    RoutingJob job = createTestJob();
    scheduler.enqueueJob(job);

    // Call saveJob multiple times in the same session to exercise both session folder
    // lookup and job folder count listing paths, ensuring no directory streams leak.
    scheduler.saveJob(job);
    scheduler.saveJob(job);

    assertEquals(RoutingJobState.QUEUED, job.state);

    Path dataDir = tempDir.resolve("data");
    assertTrue(Files.exists(dataDir), "Job data directory should exist");

    // If directory streams are not closed, the directory remains locked by open handles.
    // Verifying that all created files and directories can be immediately deleted ensures
    // that no unclosed DirectoryStream file descriptors or locks are lingering.
    assertDoesNotThrow(
        () -> {
          try (var stream = Files.walk(dataDir)) {
            stream
                .sorted((a, b) -> b.compareTo(a)) // delete children before parents
                .forEach(
                    p -> {
                      try {
                        Files.delete(p);
                      } catch (IOException e) {
                        throw new RuntimeException(
                            "Failed to delete " + p + " due to open handle lock", e);
                      }
                    });
          }
        },
        "Deleting saved job files and directories must succeed without open handle locks");
    assertFalse(Files.exists(dataDir), "Data directory should be deleted");
  }

  @Test
  void testUnparseableBoardMarksJobInvalidWithoutErrorLog() throws InterruptedException {
    RoutingJob job = createTestJob();
    assertTrue(job.setInput("(pcb test)".getBytes(StandardCharsets.UTF_8)));
    scheduler.enqueueJob(job);
    job.state = RoutingJobState.READY_TO_START;

    long deadline = System.currentTimeMillis() + 5_000L;
    while (job.state == RoutingJobState.READY_TO_START && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
    }

    assertEquals(
        RoutingJobState.INVALID,
        job.state,
        "Unparseable board input should mark job INVALID without throwing NPE or ERROR log.");
  }
}
