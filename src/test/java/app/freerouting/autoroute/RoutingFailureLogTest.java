package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    assertTrue(log.getNetFailureCounts("NET_1").isEmpty());
    assertTrue(log.getAllNetFailureCounts().isEmpty());
    assertNull(log.getItemFailureReason(item));
  }

  @Test
  void perNetFailureHistogramTracksCountsByType() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item itemA = createMockItem(101, 1);
    Item itemB = createMockItem(102, 1);

    FailureReason escapeReason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Escape doors blocked.");
    FailureReason viaReason =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "No valid via locations.");
    FailureReason designReason =
        new FailureReason(FailureReason.FailureType.DESIGN_BLOCKED, "Overlapping foreign copper.");

    log.recordFailure(itemA, 1, AutorouteAttemptState.FAILED, "Escape", escapeReason, "GND");
    log.recordFailure(itemB, 1, AutorouteAttemptState.FAILED, "Via", viaReason, "GND");
    log.recordFailure(itemA, 2, AutorouteAttemptState.FAILED, "Escape 2", escapeReason, "GND");
    log.recordFailure(itemA, 2, AutorouteAttemptState.FAILED, "Null reason", null, "GND");
    log.recordNetFailure("VCC", designReason);

    Map<FailureReason.FailureType, Integer> gndCounts = log.getNetFailureCounts("GND");
    assertEquals(2, gndCounts.size());
    assertEquals(2, gndCounts.get(FailureReason.FailureType.START_PIN_ESCAPE_FAILED));
    assertEquals(1, gndCounts.get(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED));
    assertThrows(
        UnsupportedOperationException.class,
        () -> gndCounts.put(FailureReason.FailureType.DESIGN_BLOCKED, 99));

    Map<String, Map<FailureReason.FailureType, Integer>> allCounts = log.getAllNetFailureCounts();
    assertEquals(2, allCounts.size());
    assertEquals(1, allCounts.get("VCC").get(FailureReason.FailureType.DESIGN_BLOCKED));
    assertTrue(log.getNetFailureCounts("UNKNOWN_NET").isEmpty());
    assertTrue(log.getNetFailureCounts(null).isEmpty());
  }

  @Test
  void resolveConnectionFailureReasonPrefersMostRecentItemAndFallsBackToNet() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item pinA = createMockItem(10, 1);
    Item pinB = createMockItem(11, 1);
    Item pinC = createMockItem(12, 1);

    FailureReason escapeReason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Pin A escape blocked.");
    FailureReason viaReason =
        new FailureReason(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "Pin B via blocked.");

    log.recordFailure(pinA, 1, AutorouteAttemptState.FAILED, "Escape", escapeReason, "GND");
    log.recordFailure(pinB, 1, AutorouteAttemptState.FAILED, "Via", viaReason, "GND");

    // Distinct branches resolve to their own item-level reason
    assertEquals(escapeReason, log.resolveConnectionFailureReason(pinA, pinC, "GND"));
    assertEquals(viaReason, log.resolveConnectionFailureReason(pinC, pinB, "GND"));

    // Within same pass, later sequence (pinB) wins when both endpoints have reasons
    assertEquals(viaReason, log.resolveConnectionFailureReason(pinA, pinB, "GND"));

    // Higher pass wins over earlier pass
    FailureReason clearanceReason =
        new FailureReason(
            FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "Net-level congestion.");
    log.recordFailure(pinA, 2, AutorouteAttemptState.FAILED, "Congested", clearanceReason, "GND");
    assertEquals(clearanceReason, log.resolveConnectionFailureReason(pinA, pinB, "GND"));

    // Endpoints without item-level reasons fall back to net-level reason
    Item pinD = createMockItem(13, 1);
    assertEquals(clearanceReason, log.resolveConnectionFailureReason(pinC, pinD, "GND"));
    assertNull(log.resolveItemFailureReason(pinC, pinD));
  }

  @Test
  void recordSuccessClearsItemFailureReasonButPreservesFailureCount() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item pinA = createMockItem(20, 2);
    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Pin A escape blocked.");

    log.recordFailure(pinA, 1, AutorouteAttemptState.FAILED, "Escape", reason, "NET_BUS");
    log.recordFailure(pinA, 2, AutorouteAttemptState.FAILED, "Escape", reason, "NET_BUS");
    assertEquals(2, log.getFailureCount(pinA));
    assertEquals(reason, log.getItemFailureReason(pinA));

    // Success clears stale item-level reason without altering failureCount used by ripup heuristics
    log.recordSuccess(pinA);
    assertEquals(2, log.getFailureCount(pinA));
    assertNull(log.getItemFailureReason(pinA));
    Item pinB = createMockItem(21, 2);
    assertNull(log.resolveItemFailureReason(pinA, pinB));
    // Net-level fallback still works if needed
    assertEquals(reason, log.resolveConnectionFailureReason(pinA, pinB, "NET_BUS"));

    // Safe on null and untracked items
    log.recordSuccess(null);
    log.recordSuccess(pinB);
    assertEquals(0, log.getFailureCount(pinB));
  }

  @Test
  void recordSuccessForDifferentNetPreservesOtherNetFailureReason() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item netTieItem = createMockItem(30, 1);
    Item otherItem = createMockItem(31, 1);
    FailureReason reasonNetA =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Net A escape blocked.");

    log.recordFailure(netTieItem, 1, AutorouteAttemptState.FAILED, "Escape", reasonNetA, "NET_A");

    // Success on NET_B must not clear NET_A's active item-level reason
    log.recordSuccess(netTieItem, "NET_B");
    assertEquals(reasonNetA, log.getItemFailureReason(netTieItem));
    assertEquals(reasonNetA, log.resolveItemFailureReason(netTieItem, otherItem, "NET_A"));
    // And NET_A's reason must not be attributed to NET_B
    assertNull(log.resolveItemFailureReason(netTieItem, otherItem, "NET_B"));

    // Success on NET_A clears it
    log.recordSuccess(netTieItem, "NET_A");
    assertNull(log.getItemFailureReason(netTieItem));
    assertEquals(1, log.getFailureCount(netTieItem));
  }

  @Test
  void unstructuredFailureDoesNotInflateStructuredReasonPassOrder() {
    RoutingFailureLog log = new RoutingFailureLog();
    Item pinA = createMockItem(40, 1);
    Item pinB = createMockItem(41, 1);
    FailureReason escapeReason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Pin A pass 1 escape.");
    FailureReason viaReason =
        new FailureReason(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "Pin B pass 2 via.");

    log.recordFailure(pinA, 1, AutorouteAttemptState.FAILED, "Escape", escapeReason, "GND");
    log.recordFailure(pinB, 2, AutorouteAttemptState.FAILED, "Via", viaReason, "GND");
    // Unstructured failure on pinA in pass 3 must not promote its pass-1 structured reason over
    // pinB's pass-2 structured reason
    log.recordFailure(pinA, 3, AutorouteAttemptState.FAILED, "Skipped reverse", null, "GND");

    assertEquals(viaReason, log.resolveItemFailureReason(pinA, pinB, "GND"));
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
  void serializesAndDeserializesNetFailureReasonsAndHistograms() throws Exception {
    RoutingFailureLog log = new RoutingFailureLog();
    FailureReason reason1 =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "No valid via locations.");
    FailureReason reason2 =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Escape doors blocked.");
    log.recordNetFailure("NET_SER", reason1);
    log.recordNetFailure("NET_SER", reason1);
    log.recordNetFailure("NET_SER", reason2);

    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    try (ObjectOutputStream outStream = new ObjectOutputStream(outBytes)) {
      outStream.writeObject(log);
    }

    RoutingFailureLog restored;
    try (ObjectInputStream inStream =
        new ObjectInputStream(new ByteArrayInputStream(outBytes.toByteArray()))) {
      restored = (RoutingFailureLog) inStream.readObject();
    }

    assertEquals(reason2, restored.getNetFailureReasons().get("NET_SER"));
    Map<FailureReason.FailureType, Integer> restoredCounts =
        restored.getNetFailureCounts("NET_SER");
    assertEquals(2, restoredCounts.get(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED));
    assertEquals(1, restoredCounts.get(FailureReason.FailureType.START_PIN_ESCAPE_FAILED));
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
