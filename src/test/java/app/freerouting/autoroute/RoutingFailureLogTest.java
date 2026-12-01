package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import app.freerouting.board.model.items.Item;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Unit tests for {@link RoutingFailureLog} unified item and net-level failure tracking. */
class RoutingFailureLogTest {

  private static Item createMockItem(int id, int netNo) {
    Item item = mock(Item.class);
    when(item.getId()).thenReturn(id);
    when(item.netCount()).thenReturn(1);
    when(item.getNetNumber(0)).thenReturn(netNo);
    return item;
  }

  @Test
  void recordFailureUpdatesItemAndNetReasons() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item item = createMockItem(42, 5);
    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Escape doors blocked.");

    log.recordFailure(item, 1, AutorouteAttemptState.FAILED, "Door blocked", reason, "NET_CLK");

    assertEquals(1, log.getFailureCount(item));
    assertEquals(reason, log.getNetFailureReasons().get("NET_CLK"));

    // Record another failure on pass 2
    FailureReason reason2 =
        new FailureReason(FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "No path found.");
    log.recordFailure(item, 2, AutorouteAttemptState.FAILED, "No path", reason2, "NET_CLK");

    assertEquals(2, log.getFailureCount(item));
    assertEquals(reason2, log.getNetFailureReasons().get("NET_CLK"));
  }

  @Test
  void recordNetFailureExplicitly() {
    RoutingFailureLog log = new RoutingFailureLog();
    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "All via candidate layers blocked.");

    log.recordNetFailure("NET_DATA", reason);
    assertEquals(reason, log.getNetFailureReasons().get("NET_DATA"));
  }

  @Test
  void clearResetsAllRecords() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item item = createMockItem(10, 1);
    FailureReason reason =
        new FailureReason(FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "Exhausted.");

    log.recordFailure(item, 1, AutorouteAttemptState.FAILED, "Failed", reason, "NET_1");
    assertEquals(1, log.getFailureCount(item));
    assertEquals(1, log.getNetFailureReasons().size());

    log.clear();
    assertEquals(0, log.getFailureCount(item));
    assertTrue(log.getNetFailureReasons().isEmpty());
  }

  @Test
  void nullItemAndNetHandledSafely() {
    RoutingFailureLog log = new RoutingFailureLog();
    log.recordFailure(null, 1, AutorouteAttemptState.FAILED, "details", null, null);
    log.recordNetFailure(null, null);

    assertEquals(0, log.getFailureCount(null));
    assertTrue(log.getNetFailureReasons().isEmpty());
  }

  @Test
  void nullFailureReasonPreservesExistingNetReason() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item item = createMockItem(7, 2);
    FailureReason original =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "No valid via locations.");

    log.recordFailure(item, 1, AutorouteAttemptState.FAILED, "Via blocked", original, "NET_SPI");
    log.recordFailure(
        item, 1, AutorouteAttemptState.FAILED, "Skipped reverse attempt", null, "NET_SPI");

    assertEquals(2, log.getFailureCount(item));
    assertEquals(original, log.getNetFailureReasons().get("NET_SPI"));
  }

  @Test
  void failureReasonValidatesTypeAndNormalizesNullDescription() {
    assertThrows(NullPointerException.class, () -> new FailureReason(null, "desc"));
    FailureReason reason =
        new FailureReason(FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, null);
    assertEquals("", reason.description());
  }

  @Test
  void serializesAndDeserializesNetFailureReasons() throws Exception {
    RoutingFailureLog log = new RoutingFailureLog();
    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "No valid via locations.");
    log.recordNetFailure("NET_SER", reason);

    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    try (ObjectOutputStream outStream = new ObjectOutputStream(outBytes)) {
      outStream.writeObject(log);
    }

    RoutingFailureLog restored;
    try (ObjectInputStream inStream =
        new ObjectInputStream(new ByteArrayInputStream(outBytes.toByteArray()))) {
      restored = (RoutingFailureLog) inStream.readObject();
    }

    assertEquals(reason, restored.getNetFailureReasons().get("NET_SER"));
  }

  @Test
  void everyFailureTypeHasExpectedMetadataMapping() {
    record ExpectedMetadata(
        FailureReason.FailureCategory category,
        boolean retryableWithRipup,
        boolean permanentBoardOrRuleBlocker) {}

    Map<FailureReason.FailureType, ExpectedMetadata> expected =
        new EnumMap<>(FailureReason.FailureType.class);
    expected.put(
        FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
        new ExpectedMetadata(FailureReason.FailureCategory.INTERRUPTED, false, false));
    expected.put(
        FailureReason.FailureType.INITIALIZATION_FAILED,
        new ExpectedMetadata(FailureReason.FailureCategory.INTERNAL, false, false));
    expected.put(
        FailureReason.FailureType.NO_VALID_DESTINATION_ITEMS,
        new ExpectedMetadata(FailureReason.FailureCategory.DESIGN, false, true));
    expected.put(
        FailureReason.FailureType.START_PIN_ESCAPE_FAILED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.VIA_PLACEMENT_BLOCKED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.MAX_RIPUP_DEPTH_REACHED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.LAYER_RESTRICTION_CONFLICT,
        new ExpectedMetadata(FailureReason.FailureCategory.RULES, false, true));
    expected.put(
        FailureReason.FailureType.CONNECTION_INSERTION_FAILED,
        new ExpectedMetadata(FailureReason.FailureCategory.INTERNAL, false, false));
    expected.put(
        FailureReason.FailureType.STRICT_DRC_REJECTED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.UNEXPECTED_EXCEPTION,
        new ExpectedMetadata(FailureReason.FailureCategory.INTERNAL, false, false));
    expected.put(
        FailureReason.FailureType.TRACE_WIDTH_TOO_WIDE,
        new ExpectedMetadata(FailureReason.FailureCategory.RULES, false, true));
    expected.put(
        FailureReason.FailureType.RIPUP_DISALLOWED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.RIPUP_BLOCKED,
        new ExpectedMetadata(FailureReason.FailureCategory.CONGESTION, true, false));
    expected.put(
        FailureReason.FailureType.DESIGN_BLOCKED,
        new ExpectedMetadata(FailureReason.FailureCategory.DESIGN, false, true));

    assertEquals(
        FailureReason.FailureType.values().length,
        expected.size(),
        "Every FailureType constant must have an explicit metadata expectation");

    for (FailureReason.FailureType type : FailureReason.FailureType.values()) {
      ExpectedMetadata meta = expected.get(type);
      assertNotNull(meta, "Missing expected metadata for " + type);
      assertEquals(meta.category(), type.category(), "Unexpected category for " + type);
      assertEquals(
          meta.retryableWithRipup(),
          type.isRetryableWithRipup(),
          "Unexpected retryableWithRipup for " + type);
      assertEquals(
          meta.permanentBoardOrRuleBlocker(),
          type.isPermanentBoardOrRuleBlocker(),
          "Unexpected permanentBoardOrRuleBlocker for " + type);
    }
  }

  @ParameterizedTest
  @EnumSource(FailureReason.FailureType.class)
  void failureTypeMetadataInvariantsHold(FailureReason.FailureType type) {
    assertNotNull(type.category(), "category must not be null for " + type);
    assertFalse(
        type.isRetryableWithRipup() && type.isPermanentBoardOrRuleBlocker(),
        type + " cannot be both retryable with rip-up and a permanent board/rule blocker");
    if (type.category() == FailureReason.FailureCategory.DESIGN
        || type.category() == FailureReason.FailureCategory.RULES) {
      assertTrue(
          type.isPermanentBoardOrRuleBlocker(),
          type + " in category " + type.category() + " must be a permanent board/rule blocker");
      assertFalse(
          type.isRetryableWithRipup(),
          type + " in category " + type.category() + " must not be retryable with rip-up");
    } else if (type.category() == FailureReason.FailureCategory.CONGESTION) {
      assertTrue(
          type.isRetryableWithRipup(), type + " in CONGESTION must be retryable with rip-up");
      assertFalse(
          type.isPermanentBoardOrRuleBlocker(),
          type + " in CONGESTION must not be a permanent board/rule blocker");
    } else {
      assertFalse(
          type.isRetryableWithRipup(),
          type + " in category " + type.category() + " must not be retryable with rip-up");
      assertFalse(
          type.isPermanentBoardOrRuleBlocker(),
          type + " in category " + type.category() + " must not be a permanent board/rule blocker");
    }
  }
}
