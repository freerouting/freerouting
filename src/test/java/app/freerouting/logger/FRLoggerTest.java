package app.freerouting.logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("AbbreviationAsWordInName")
class FRLoggerTest {

  @Test
  void repeatedWarningIsLoggedOnlyAtPowersOfTen() {
    var topic = UUID.randomUUID();
    for (var i = 0; i < 2000; i++) {
      FRLogger.warn("repeated warning " + topic, topic);
    }

    var expected = new String[12];
    Arrays.fill(expected, 0, 9, "repeated warning");
    expected[9] = "repeated warning (repeated 10 times)";
    expected[10] = "repeated warning (repeated 100 times)";
    expected[11] = "repeated warning (repeated 1000 times)";
    var messages =
        Arrays.stream(FRLogger.getLogEntries().getEntries(null, topic))
            .map(entry -> entry.getMessage().replace(" " + topic, ""))
            .toArray(String[]::new);
    assertArrayEquals(expected, messages);
  }

  @Test
  void nullWarningDoesNotThrow() {
    var topic = UUID.randomUUID();
    assertDoesNotThrow(() -> FRLogger.warn(null, topic));
  }
}
