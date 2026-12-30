package app.freerouting.drc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.drc.ParallelRunReport.Report;
import app.freerouting.drc.ParallelRunReport.Segment;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for report-only parallel-run isolation analysis (#1256). */
class ParallelRunReportTest {

  @Test
  void reportsParallelRunExceedingThresholdAndIgnoresFarOrPerpendicularSegments() {
    List<Segment> segments =
        List.of(
            // RF victim along y = 0, x in [0, 10 mm], half-width 100 um
            new Segment(1, "RF_IN", "RF", 0, 0, 0, 10000, 0, 100),
            // SPI aggressor parallel at y = 500 um (edge gap = 300 um), overlaps 6 mm
            new Segment(2, "SPI_CLK", "SPI", 0, 2000, 500, 8000, 500, 100),
            // Far digital trace at y = 5000 um (outside 1000 um spacing band)
            new Segment(3, "LED", "DIG", 0, 0, 5000, 10000, 5000, 100),
            // Perpendicular crossing trace
            new Segment(4, "RST", "DIG", 0, 5000, -2000, 5000, 2000, 100),
            // Same net on same layer (parallel to RF_IN at y = 0, outside SPI_CLK spacing band)
            new Segment(1, "RF_IN", "RF", 0, 0, -1000, 10000, -1000, 100),
            // Different layer (must be excluded)
            new Segment(5, "SPI_MOSI", "SPI", 1, 0, 400, 10000, 400, 100));

    Report report = ParallelRunReport.analyzeSegments(segments, 1000.0, 5.0, "RF", "SPI");
    assertEquals(1, report.violations().size());
    ParallelRunReport.Violation v = report.violations().getFirst();
    assertEquals("RF_IN", v.netA());
    assertEquals("SPI_CLK", v.netB());
    assertEquals(0, v.layer());
    assertEquals(6.0, v.parallelLengthMm(), 1e-6);
    assertEquals(300.0, v.minSpacingUm(), 1e-6);
    assertTrue(report.formatSummary().contains("1 violation(s)"));
  }

  @Test
  void returnsNoViolationsWhenBelowMaxParallelLength() {
    List<Segment> segments =
        List.of(
            new Segment(1, "RF_IN", "RF", 0, 0, 0, 10000, 0, 100),
            new Segment(2, "SPI_CLK", "SPI", 0, 0, 500, 3000, 500, 100));

    Report report = ParallelRunReport.analyzeSegments(segments, 1000.0, 5.0, null, null);
    assertTrue(report.violations().isEmpty());
    assertEquals(3.0, report.maxObservedMm(), 1e-6);
  }
}
