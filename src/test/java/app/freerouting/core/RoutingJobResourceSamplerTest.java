package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.util.RuntimeTelemetryProvider;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link RoutingJobResourceSampler}. */
class RoutingJobResourceSamplerTest {

  @Test
  void measuresPerJobDeltasAndMonotonicPeakHeap() {
    FakeTelemetryProvider telemetry =
        new FakeTelemetryProvider(500_000_000L, 10L * 1024L * 1024L, 64.0f);
    RouterJobResourceUsage usage = new RouterJobResourceUsage();
    usage.ioRead = 1.5f;
    usage.ioWrite = 2.5f;

    RoutingJobResourceSampler sampler = new RoutingJobResourceSampler(usage, 42L, telemetry);
    assertEquals(64.0f, usage.peakMemoryUsed, 1e-4f);

    telemetry.cpuNanos = 1_750_000_000L; // +1.25s
    telemetry.allocatedBytes = 42L * 1024L * 1024L; // +32 MB
    telemetry.heapMb = 128.5f;
    sampler.sample();

    assertEquals(1.25f, usage.cpuTimeUsed, 1e-4f);
    assertEquals(32.0f, usage.maxMemoryUsed, 1e-4f);
    assertEquals(128.5f, usage.peakMemoryUsed, 1e-4f);

    // Heap drop or thread exit (-1L) must not decrease recorded values
    telemetry.cpuNanos = -1L;
    telemetry.allocatedBytes = -1L;
    telemetry.heapMb = 48.0f;
    sampler.sample();

    assertEquals(1.25f, usage.cpuTimeUsed, 1e-4f);
    assertEquals(32.0f, usage.maxMemoryUsed, 1e-4f);
    assertEquals(128.5f, usage.peakMemoryUsed, 1e-4f);
    assertEquals(1.5f, usage.ioRead, 1e-4f);
    assertEquals(2.5f, usage.ioWrite, 1e-4f);
  }

  @Test
  void handlesUnsupportedThreadMetricsGracefully() {
    RouterJobResourceUsage usage = new RouterJobResourceUsage();
    RoutingJobResourceSampler sampler =
        new RoutingJobResourceSampler(
            usage, Thread.currentThread().threadId(), RuntimeTelemetryProvider.fallback());

    sampler.sample();

    assertEquals(0.0f, usage.cpuTimeUsed, 1e-6f);
    assertEquals(0.0f, usage.maxMemoryUsed, 1e-6f);
    assertTrue(usage.peakMemoryUsed > 0.0f, "Peak heap should still be populated via fallback");
  }

  @Test
  void forCurrentThreadInitializesNullResourceUsageAndRejectsNullJob() {
    assertThrows(
        IllegalArgumentException.class, () -> RoutingJobResourceSampler.forCurrentThread(null));

    RoutingJob job = new RoutingJob();
    job.resourceUsage = null;

    RoutingJobResourceSampler sampler = RoutingJobResourceSampler.forCurrentThread(job);
    sampler.sample();

    assertNotNull(job.resourceUsage);
    assertTrue(job.resourceUsage.peakMemoryUsed > 0.0f);
  }

  private static final class FakeTelemetryProvider implements RuntimeTelemetryProvider {
    long cpuNanos;
    long allocatedBytes;
    float heapMb;

    FakeTelemetryProvider(long cpuNanos, long allocatedBytes, float heapMb) {
      this.cpuNanos = cpuNanos;
      this.allocatedBytes = allocatedBytes;
      this.heapMb = heapMb;
    }

    @Override
    public long currentThreadCpuNanos() {
      return cpuNanos;
    }

    @Override
    public long threadCpuNanos(long threadId) {
      return cpuNanos;
    }

    @Override
    public long currentThreadAllocatedBytes() {
      return allocatedBytes;
    }

    @Override
    public long threadAllocatedBytes(long threadId) {
      return allocatedBytes;
    }

    @Override
    public float currentHeapUsageMb() {
      return heapMb;
    }
  }
}
