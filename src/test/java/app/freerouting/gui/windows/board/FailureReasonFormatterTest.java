package app.freerouting.gui.windows.board;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class FailureReasonFormatterTest {

  @Test
  void everyFailureTypeHasLocalizedDisplayNameAndGuidance() {
    for (FailureReason.FailureType type : FailureReason.FailureType.values()) {
      String label = FailureReasonFormatter.formatType(type, Locale.ENGLISH);
      String guidance = FailureReasonFormatter.formatGuidance(type, Locale.ENGLISH);

      assertNotNull(label, "Missing display label for " + type);
      assertFalse(label.isBlank(), "Blank display label for " + type);
      assertNotEquals(type.messageKey(), label, "Unresolved i18n key for display label of " + type);

      assertNotNull(guidance, "Missing guidance for " + type);
      assertFalse(guidance.isBlank(), "Blank guidance for " + type);
      assertNotEquals(type.guidanceKey(), guidance, "Unresolved i18n key for guidance of " + type);
    }
  }

  @Test
  void fieldLabelsAreLocalized() {
    String reasonLabel = FailureReasonFormatter.reasonLabel(Locale.ENGLISH);
    String guidanceLabel = FailureReasonFormatter.guidanceLabel(Locale.ENGLISH);

    assertFalse(reasonLabel.isBlank());
    assertNotEquals("failure_reason_label", reasonLabel);
    assertFalse(guidanceLabel.isBlank());
    assertNotEquals("failure_guidance_label", guidanceLabel);
    assertTrue(FailureReasonFormatter.formatType(null, Locale.ENGLISH).isEmpty());
    assertTrue(FailureReasonFormatter.formatGuidance(null, Locale.ENGLISH).isEmpty());
  }
}
