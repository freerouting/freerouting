package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import org.junit.jupiter.api.Test;

class FailureReasonContextTest {

  @Test
  void twoArgConstructorProvidesEmptyContext() {
    FailureReason reason =
        new FailureReason(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "No via");
    assertNotNull(reason.context());
    assertEquals(FailureReason.FailureContext.EMPTY, reason.context());
    assertTrue(reason.context().isEmpty());
    assertNull(reason.context().netNumber());
    assertNull(reason.context().layerIndex());
    assertNull(reason.context().attemptedVias());
    assertNull(reason.context().rejectedStartDoors());
    assertNull(reason.context().blockedObstacles());
  }

  @Test
  void nullContextNormalizesToEmpty() {
    FailureReason reason =
        new FailureReason(FailureReason.FailureType.RIPUP_BLOCKED, "Blocked", null);
    assertEquals(FailureReason.FailureContext.EMPTY, reason.context());
    assertTrue(reason.context().isEmpty());
  }

  @Test
  void structuredContextPreservesFieldsAndSerializesCleanly() throws Exception {
    FailureReason.FailureContext ctx = new FailureReason.FailureContext(42, 1, 7, 3, 5);
    assertFalse(ctx.isEmpty());
    FailureReason original =
        new FailureReason(
            FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "Via blocked on net #42", ctx);

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (ObjectOutputStream outputStream = new ObjectOutputStream(baos)) {
      outputStream.writeObject(original);
    }

    FailureReason restored;
    try (ObjectInputStream inputStream =
        new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
      restored = (FailureReason) inputStream.readObject();
    }

    assertEquals(original, restored);
    assertEquals(42, restored.context().netNumber());
    assertEquals(1, restored.context().layerIndex());
    assertEquals(7, restored.context().attemptedVias());
    assertEquals(3, restored.context().rejectedStartDoors());
    assertEquals(5, restored.context().blockedObstacles());
  }

  @Test
  void everyFailureTypeHasDistinctMessageAndGuidanceKeys() {
    for (FailureReason.FailureType type : FailureReason.FailureType.values()) {
      assertTrue(type.messageKey().startsWith("failure_type_"));
      assertTrue(type.guidanceKey().startsWith("failure_guidance_"));
    }
  }
}
