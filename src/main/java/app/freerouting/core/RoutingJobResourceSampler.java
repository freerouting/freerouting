package app.freerouting.core;

import app.freerouting.util.RuntimeTelemetryProvider;
import java.util.Objects;

/**
 * Reusable, thread-safe sampler that updates a {@link RouterJobResourceUsage} instance with per-job
 * CPU time, cumulative thread allocation, and peak heap usage via {@link RuntimeTelemetryProvider}.
 *
 * <p>Captures per-thread CPU and allocation baselines at construction so synchronous in-process
 * executions on a reused calling thread measure only the delta consumed by the current job, while
 * remaining accurate for dedicated job threads whose initial baselines start near zero.
 */
public final class RoutingJobResourceSampler {

  private static final float NANOS_PER_SECOND = 1_000_000_000.0f;
  private static final float BYTES_PER_MEGABYTE = 1024.0f * 1024.0f;

  private final RouterJobResourceUsage target;
  private final long targetThreadId;
  private final RuntimeTelemetryProvider telemetryProvider;
  private final long baselineCpuNanos;
  private final long baselineAllocatedBytes;

  /**
   * Creates a sampler bound to the specified resource-usage target and thread ID.
   *
   * @param target the resource-usage object to update (must not be {@code null})
   * @param targetThreadId JVM thread ID of the thread executing the routing job
   * @param telemetryProvider telemetry provider used to read CPU, allocation, and heap metrics
   */
  public RoutingJobResourceSampler(
      RouterJobResourceUsage target,
      long targetThreadId,
      RuntimeTelemetryProvider telemetryProvider) {
    this.target = Objects.requireNonNull(target, "target must not be null");
    this.targetThreadId = targetThreadId;
    this.telemetryProvider =
        Objects.requireNonNull(telemetryProvider, "telemetryProvider must not be null");
    this.baselineCpuNanos = telemetryProvider.threadCpuNanos(targetThreadId);
    this.baselineAllocatedBytes = telemetryProvider.threadAllocatedBytes(targetThreadId);
    sampleHeap();
  }

  /** Creates a sampler tracking the calling thread for the given {@link RoutingJob}. */
  public static RoutingJobResourceSampler forCurrentThread(RoutingJob job) {
    return forThread(job, Thread.currentThread().threadId());
  }

  /** Creates a sampler tracking {@code targetThreadId} for the given {@link RoutingJob}. */
  public static RoutingJobResourceSampler forThread(RoutingJob job, long targetThreadId) {
    if (job == null) {
      throw new IllegalArgumentException("job must not be null");
    }
    if (job.resourceUsage == null) {
      job.resourceUsage = new RouterJobResourceUsage();
    }
    return new RoutingJobResourceSampler(
        job.resourceUsage, targetThreadId, RuntimeTelemetryProvider.get());
  }

  /**
   * Samples current CPU time, cumulative thread allocation, and heap usage, updating the bound
   * {@link RouterJobResourceUsage} monotonically.
   */
  public synchronized void sample() {
    long cpuNanos = telemetryProvider.threadCpuNanos(targetThreadId);
    if (cpuNanos >= 0L) {
      long deltaNanos =
          baselineCpuNanos >= 0L ? Math.max(0L, cpuNanos - baselineCpuNanos) : cpuNanos;
      float cpuSeconds = deltaNanos / NANOS_PER_SECOND;
      if (cpuSeconds > target.cpuTimeUsed) {
        target.cpuTimeUsed = cpuSeconds;
      }
    }

    long allocatedBytes = telemetryProvider.threadAllocatedBytes(targetThreadId);
    if (allocatedBytes >= 0L) {
      long deltaBytes =
          baselineAllocatedBytes >= 0L
              ? Math.max(0L, allocatedBytes - baselineAllocatedBytes)
              : allocatedBytes;
      float allocatedMb = deltaBytes / BYTES_PER_MEGABYTE;
      if (allocatedMb > target.maxMemoryUsed) {
        target.maxMemoryUsed = allocatedMb;
      }
    }

    sampleHeap();
  }

  private void sampleHeap() {
    float heapUsedMb = telemetryProvider.currentHeapUsageMb();
    if (heapUsedMb > target.peakMemoryUsed) {
      target.peakMemoryUsed = heapUsedMb;
    }
  }
}
