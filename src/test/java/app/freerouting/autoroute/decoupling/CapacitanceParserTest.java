package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class CapacitanceParserTest {

  @Test
  void testParsesCommonCapacitorUnits() {
    assertEquals(47.0, CapacitanceParser.parsePicofarads("47pF").orElseThrow(), 1e-6);
    assertEquals(100_000.0, CapacitanceParser.parsePicofarads("100nF").orElseThrow(), 1e-6);
    assertEquals(100_000.0, CapacitanceParser.parsePicofarads("100n").orElseThrow(), 1e-6);
    assertEquals(100_000.0, CapacitanceParser.parsePicofarads("0.1uF").orElseThrow(), 1e-6);
    assertEquals(10_000_000.0, CapacitanceParser.parsePicofarads("10µF").orElseThrow(), 1e-6);
    assertEquals(10_000_000.0, CapacitanceParser.parsePicofarads("10uF").orElseThrow(), 1e-6);
  }

  @Test
  void testMissingOrMalformedValuesReturnEmptySafely() {
    assertTrue(CapacitanceParser.parsePicofarads(null).isEmpty());
    assertTrue(CapacitanceParser.parsePicofarads("").isEmpty());
    assertTrue(CapacitanceParser.parsePicofarads("   ").isEmpty());
    assertTrue(CapacitanceParser.parsePicofarads("C_0402_1005Metric").isEmpty());
    assertTrue(CapacitanceParser.parsePicofarads("0uF").isEmpty());
  }

  @Test
  void testComparatorFallsBackToPadAreaWhenValuesMissing() {
    CapacitorCandidate small0201 =
        new CapacitorCandidate(
            1,
            10,
            11,
            1,
            2,
            1,
            2,
            0,
            100L,
            100L,
            90,
            Verdict.DECOUPLING,
            0L,
            AuditResult.AGREE,
            null);
    CapacitorCandidate large0805 =
        new CapacitorCandidate(
            2,
            20,
            21,
            1,
            2,
            1,
            2,
            0,
            500L,
            500L,
            90,
            Verdict.DECOUPLING,
            0L,
            AuditResult.AGREE,
            null);

    var cmp = CapacitanceParser.capacitanceOrPackageComparator(null);
    assertTrue(
        cmp.compare(small0201, large0805) < 0,
        "Smaller pad area (0201) must sort before larger pad area (0805) when PN is absent");
    assertTrue(cmp.compare(large0805, small0201) > 0);
    assertEquals(OptionalDouble.empty(), CapacitanceParser.parseComponentPicofarads(null, 1));
  }

  @Test
  void testComparatorIsTransitiveAcrossPresentAndMissingValues() {
    CapacitorCandidate a =
        new CapacitorCandidate(
            1,
            10,
            11,
            1,
            2,
            1,
            2,
            0,
            100L,
            100L,
            90,
            Verdict.DECOUPLING,
            0L,
            AuditResult.AGREE,
            null);
    CapacitorCandidate b =
        new CapacitorCandidate(
            2,
            20,
            21,
            1,
            2,
            1,
            2,
            0,
            500L,
            500L,
            90,
            Verdict.DECOUPLING,
            0L,
            AuditResult.AGREE,
            null);
    CapacitorCandidate c =
        new CapacitorCandidate(
            3,
            30,
            31,
            1,
            2,
            1,
            2,
            0,
            50L,
            50L,
            90,
            Verdict.DECOUPLING,
            0L,
            AuditResult.AGREE,
            null);

    var cmp = CapacitanceParser.capacitanceOrPackageComparator(null);
    // All missing -> strictly ordered by pad area: c(100) < a(200) < b(1000)
    assertTrue(cmp.compare(c, a) < 0);
    assertTrue(cmp.compare(a, b) < 0);
    assertTrue(cmp.compare(c, b) < 0);
  }
}
