package app.freerouting.gui.windows.board;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.actions.ItemInfoPrinter;
import app.freerouting.drc.AirLine;
import app.freerouting.util.TextManager;
import java.util.Locale;

/** Wrapper record for displaying information about an AirLine in the ItemInfoPrinter. */
public record AirLineInfo(AirLine airline, FailureReason failureReason, Locale locale)
    implements ItemInfoPrinter.Printable {

  /** Creates an {@code AirLineInfo} without an attached failure reason. */
  public AirLineInfo(AirLine airline) {
    this(airline, null, Locale.ENGLISH);
  }

  @Override
  public void printInfo(ItemInfoPrinter printer, Locale infoLocale) {
    Locale effectiveLocale = infoLocale != null ? infoLocale : this.locale;
    TextManager tm = new TextManager(AirLine.class, effectiveLocale);

    printer.appendBold(tm.getText("incomplete"));
    printer.append(" " + tm.getText("net") + " ");
    printer.append(airline.net.name);
    printer.append(" " + tm.getText("from") + " ", "Incomplete Start Item", airline.fromItem);
    printer.append(airline.fromCorner);
    printer.append(" " + tm.getText("to") + " ", "Incomplete End Item", airline.toItem);
    printer.append(airline.toCorner);
    if (this.failureReason != null) {
      printer.newline();
      printer.appendBold(FailureReasonFormatter.reasonLabel(effectiveLocale) + ": ");
      printer.append(FailureReasonFormatter.formatType(this.failureReason.type(), effectiveLocale));
      printer.newline();
      printer.appendBold(FailureReasonFormatter.guidanceLabel(effectiveLocale) + ": ");
      printer.append(
          FailureReasonFormatter.formatGuidance(this.failureReason.type(), effectiveLocale));
    }
    printer.newline();
  }

  @Override
  public String toString() {
    if (this.failureReason == null) {
      return this.airline.toString();
    }
    return this.airline.toString()
        + " ["
        + FailureReasonFormatter.formatType(this.failureReason.type(), this.locale)
        + "]";
  }
}
