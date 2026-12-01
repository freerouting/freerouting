package app.freerouting.gui.windows.board;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.util.TextManager;
import java.util.Locale;

/**
 * Formats {@link FailureReason} diagnostics into localized GUI strings using Freerouting's {@link
 * TextManager} resource bundles.
 */
final class FailureReasonFormatter {

  private FailureReasonFormatter() {}

  /** Returns the localized display label for a {@link FailureReason.FailureType}. */
  static String formatType(FailureReason.FailureType type, Locale locale) {
    if (type == null) {
      return "";
    }
    TextManager tm = new TextManager(FailureReason.class, resolveLocale(locale));
    return tm.getText(type.messageKey());
  }

  /** Returns the localized actionable guidance for a {@link FailureReason.FailureType}. */
  static String formatGuidance(FailureReason.FailureType type, Locale locale) {
    if (type == null) {
      return "";
    }
    TextManager tm = new TextManager(FailureReason.class, resolveLocale(locale));
    return tm.getText(type.guidanceKey());
  }

  /** Returns the localized label for the failure reason field. */
  static String reasonLabel(Locale locale) {
    TextManager tm = new TextManager(FailureReason.class, resolveLocale(locale));
    return tm.getText("failure_reason_label");
  }

  /** Returns the localized label for the failure guidance field. */
  static String guidanceLabel(Locale locale) {
    TextManager tm = new TextManager(FailureReason.class, resolveLocale(locale));
    return tm.getText("failure_guidance_label");
  }

  private static Locale resolveLocale(Locale locale) {
    return locale != null ? locale : Locale.ENGLISH;
  }
}
