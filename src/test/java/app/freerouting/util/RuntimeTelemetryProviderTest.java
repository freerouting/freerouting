package app.freerouting.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.management.JvmRuntimeTelemetryProvider;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link RuntimeTelemetryProvider} discovery, JVM provider, and fallback. */
class RuntimeTelemetryProviderTest {

  @Test
  void serviceLoaderDiscoversProviderWithValidOrUnsupportedMetrics() {
    RuntimeTelemetryProvider provider = RuntimeTelemetryProvider.get();
    if (ModuleLayer.boot().findModule("java.management").isPresent()
        && ModuleLayer.boot().findModule("jdk.management").isPresent()) {
      assertInstanceOf(JvmRuntimeTelemetryProvider.class, provider);
    }

    long currentId = Thread.currentThread().threadId();
    long cpuNanos = provider.currentThreadCpuNanos();
    assertTrue(cpuNanos == -1L || cpuNanos >= 0L);
    long threadCpuNanos = provider.threadCpuNanos(currentId);
    assertTrue(threadCpuNanos == -1L || threadCpuNanos >= cpuNanos);
    float cpuSeconds = provider.currentThreadCpuSeconds();
    assertTrue(cpuNanos < 0L ? cpuSeconds == -1f : cpuSeconds >= 0f);

    long allocatedBytes = provider.currentThreadAllocatedBytes();
    assertTrue(allocatedBytes == -1L || allocatedBytes >= 0L);
    long threadAllocatedBytes = provider.threadAllocatedBytes(currentId);
    assertTrue(threadAllocatedBytes == -1L || threadAllocatedBytes >= allocatedBytes);
    float allocatedMb = provider.currentThreadAllocatedMb();
    assertTrue(allocatedBytes < 0L ? allocatedMb == -1f : allocatedMb >= 0f);

    assertTrue(provider.currentHeapUsageMb() > 0f);
  }

  @Test
  void fallbackReturnsUnsupportedMarkersAndPositiveHeapUsage() {
    RuntimeTelemetryProvider fallback = RuntimeTelemetryProvider.fallback();
    long currentId = Thread.currentThread().threadId();
    assertEquals(-1L, fallback.currentThreadCpuNanos());
    assertEquals(-1L, fallback.threadCpuNanos(currentId));
    assertEquals(-1f, fallback.currentThreadCpuSeconds());
    assertEquals(-1L, fallback.currentThreadAllocatedBytes());
    assertEquals(-1L, fallback.threadAllocatedBytes(currentId));
    assertEquals(-1f, fallback.currentThreadAllocatedMb());
    assertTrue(fallback.currentHeapUsageMb() > 0f);
  }

  @Test
  void defaultMethodsConvertNegativeRawValuesToNegativeOneFloat() {
    RuntimeTelemetryProvider unsupported =
        new RuntimeTelemetryProvider() {
          @Override
          public long currentThreadCpuNanos() {
            return -5L;
          }

          @Override
          public long currentThreadAllocatedBytes() {
            return -10L;
          }

          @Override
          public float currentHeapUsageMb() {
            return 0f;
          }
        };

    assertEquals(-1f, unsupported.currentThreadCpuSeconds());
    assertEquals(-1f, unsupported.currentThreadAllocatedMb());
  }
}
