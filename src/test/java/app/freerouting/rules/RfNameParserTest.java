package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class RfNameParserTest {

  @Test
  void parsesFrequencyImpedanceAndCurrentInAnyOrderAndCase() {
    RfNetSpec spec = RfNameParser.parseName("RF_145MHz_100R_3A7").spec();
    assertEquals(145.0e6, spec.frequencyHz(), 1e-6);
    assertEquals(100.0, spec.impedanceOhm(), 1e-9);
    assertEquals(3.7, spec.currentAmpere(), 1e-9);
    assertNull(spec.powerWatt());
    assertNull(spec.swr());
    assertNull(spec.peakVoltageVolt());

    RfNetSpec reordered = RfNameParser.parseName("rf_3.7A_2.4GHz_50R").spec();
    assertEquals(2.4e9, reordered.frequencyHz(), 1e-3);
    assertEquals(50.0, reordered.impedanceOhm(), 1e-9);
    assertEquals(3.7, reordered.currentAmpere(), 1e-9);

    RfNetSpec embedded = RfNameParser.parseName("RF_2G4Hz_70R7_500mA").spec();
    assertEquals(2.4e9, embedded.frequencyHz(), 1e-3);
    assertEquals(70.7, embedded.impedanceOhm(), 1e-9);
    assertEquals(0.5, embedded.currentAmpere(), 1e-9);

    RfNetSpec kilo = RfNameParser.parseName("RF_500kHz_70.7R").spec();
    assertEquals(500.0e3, kilo.frequencyHz(), 1e-6);
    assertEquals(70.7, kilo.impedanceOhm(), 1e-9);
    assertNull(kilo.currentAmpere());
  }

  @Test
  void freeTextPartsAreIgnoredAndRfGndChangesNothing() {
    RfNetSpec spec = RfNameParser.parseName("RF_100R_3A7_COMBINER1").spec();
    assertEquals(100.0, spec.impedanceOhm(), 1e-9);
    assertEquals(3.7, spec.currentAmpere(), 1e-9);
    assertNull(spec.frequencyHz());

    RfNameParser.ParseResult gnd = RfNameParser.parseName("RF_GND");
    assertFalse(gnd.spec().hasAnyValue());
    assertTrue(gnd.warnings().isEmpty());
  }

  @Test
  void duplicateAndInvalidDigitPartsWarnWhenValueIsPresent() {
    RfNameParser.ParseResult duplicate = RfNameParser.parseName("RF_50R_100R");
    assertNull(duplicate.spec().impedanceOhm());
    assertTrue(duplicate.warnings().stream().anyMatch(text -> text.contains("twice")));

    RfNameParser.ParseResult invalid = RfNameParser.parseName("RF_100R_12X");
    assertEquals(100.0, invalid.spec().impedanceOhm(), 1e-9);
    assertTrue(invalid.warnings().stream().anyMatch(text -> text.contains("12X")));

    RfNameParser.ParseResult onlyInvalid = RfNameParser.parseName("RF_12X");
    assertFalse(onlyInvalid.spec().hasAnyValue());
    assertTrue(onlyInvalid.warnings().isEmpty());
  }

  @Test
  void rejectsZeroAndNegativeValues() {
    assertFalse(RfNameParser.parseName("RF_0R").spec().hasAnyValue());
    RfNameParser.ParseResult negative = RfNameParser.parseName("RF_100R_-3A");
    assertEquals(100.0, negative.spec().impedanceOhm(), 1e-9);
    assertNull(negative.spec().currentAmpere());
    assertFalse(negative.warnings().isEmpty());
  }

  @Test
  void parsesNetLabelLeafAndCompositeClassNames() {
    RfNetSpec label = RfNameParser.parseNetLabel("/PA/RF_145MHz_100R_3A7_ANT").spec();
    assertEquals(145.0e6, label.frequencyHz(), 1e-6);
    assertEquals(100.0, label.impedanceOhm(), 1e-9);
    assertEquals(3.7, label.currentAmpere(), 1e-9);

    RfNetSpec composite = RfNameParser.parseClassName("RF_145MHz_100R,RF_50R_2A").spec();
    assertEquals(145.0e6, composite.frequencyHz(), 1e-6);
    assertEquals(100.0, composite.impedanceOhm(), 1e-9);
    assertEquals(2.0, composite.currentAmpere(), 1e-9);

    assertFalse(RfNameParser.parseClassName("HighVoltage").spec().hasAnyValue());
  }

  @Test
  void parsesPowerSwrAndVoltageWithoutChangingEarlierNames() {
    RfNetSpec spec = RfNameParser.parseName("RF_145MHz_100R_1400W_SWR3").spec();
    assertEquals(145.0e6, spec.frequencyHz(), 1e-6);
    assertEquals(100.0, spec.impedanceOhm(), 1e-9);
    assertEquals(1400.0, spec.powerWatt(), 1e-9);
    assertEquals(3.0, spec.swr(), 1e-9);

    assertEquals(1400.0, RfNameParser.parseName("RF_1.4kW").spec().powerWatt(), 1e-9);
    assertEquals(1400.0, RfNameParser.parseName("RF_1kW4").spec().powerWatt(), 1e-9);
    assertEquals(0.5, RfNameParser.parseName("RF_500mW").spec().powerWatt(), 1e-9);
    assertEquals(2.5, RfNameParser.parseName("RF_SWR2.5").spec().swr(), 1e-9);
    assertEquals(2.5, RfNameParser.parseName("RF_SWR2R5").spec().swr(), 1e-9);
    assertEquals(3.0, RfNameParser.parseName("RF_VSWR3").spec().swr(), 1e-9);
    assertEquals(600.0, RfNameParser.parseName("RF_600V").spec().peakVoltageVolt(), 1e-9);
    assertEquals(1200.0, RfNameParser.parseName("RF_1.2kV").spec().peakVoltageVolt(), 1e-9);
    assertEquals(1200.0, RfNameParser.parseName("RF_1kV2").spec().peakVoltageVolt(), 1e-9);

    RfNameParser.ParseResult low = RfNameParser.parseName("RF_100R_SWR0.5");
    assertEquals(100.0, low.spec().impedanceOhm(), 1e-9);
    assertNull(low.spec().swr());
    assertTrue(low.warnings().stream().anyMatch(text -> text.contains("SWR0.5")));

    RfNetSpec bridge = RfNameParser.parseName("RF_100R_SWR_BRIDGE").spec();
    assertEquals(100.0, bridge.impedanceOhm(), 1e-9);
    assertNull(bridge.swr());

    RfNameParser.ParseResult duplicate = RfNameParser.parseName("RF_1400W_1000W");
    assertNull(duplicate.spec().powerWatt());
    assertTrue(duplicate.warnings().stream().anyMatch(text -> text.contains("power twice")));
  }

  @Test
  void parsingDoesNotDependOnCommaDecimalLocale() {
    Locale previous = Locale.getDefault();
    try {
      Locale.setDefault(Locale.GERMANY);
      RfNetSpec spec = RfNameParser.parseName("RF_2.4GHz_70.7R_3.7A").spec();
      assertEquals(2.4e9, spec.frequencyHz(), 1e-3);
      assertEquals(70.7, spec.impedanceOhm(), 1e-9);
      assertEquals(3.7, spec.currentAmpere(), 1e-9);
    } finally {
      Locale.setDefault(previous);
    }
  }
}
