package app.freerouting.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Calculates the highest RMS current and peak voltage on an RF line from power, impedance and SWR.
 *
 * <p>With forward power {@code P}, impedance {@code Z} and SWR {@code S}:
 *
 * <ul>
 *   <li>{@code g = (S - 1) / (S + 1)}
 *   <li>{@code I = sqrt(P / Z) * (1 + g)}
 *   <li>{@code V = sqrt(2 * P * Z) * (1 + g)}
 * </ul>
 *
 * <p>An entered current or peak voltage wins over the calculated value. Amplitude-modulated signals
 * and SSB have a higher peak envelope power than the average power, so those users should enter the
 * peak voltage themselves.
 */
public final class RfLineCalculator {

  private RfLineCalculator() {}

  /**
   * Resulting current and voltage for one net.
   *
   * @param currentAmpere resulting RMS current, or {@code null}
   * @param peakVoltageVolt resulting peak voltage, or {@code null}
   * @param swrUsed SWR used for the calculation, or {@code null} when no calculation used SWR
   * @param matchedLoadAssumed {@code true} when SWR was missing and 1 was used
   * @param currentCalculated {@code true} when the resulting current was calculated
   * @param voltageCalculated {@code true} when the resulting peak voltage was calculated
   * @param warnings calculation warnings
   */
  public record Result(
      Double currentAmpere,
      Double peakVoltageVolt,
      Double swrUsed,
      boolean matchedLoadAssumed,
      boolean currentCalculated,
      boolean voltageCalculated,
      List<String> warnings) {

    /** Copies the warning list. */
    public Result {
      warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
  }

  /**
   * Calculates current and peak voltage from the effective entered quantities. {@code netName} is
   * used only in warning text.
   */
  public static Result calculate(String netName, RfNetSpec spec) {
    RfNetSpec values = spec != null ? spec : RfNetSpec.EMPTY;
    List<String> warnings = new ArrayList<>();
    Double calculatedCurrent = null;
    Double calculatedVoltage = null;
    Double swrUsed = null;
    boolean matched = false;

    if (values.powerWatt() != null && values.impedanceOhm() != null) {
      double swr = 1.0;
      if (values.swr() != null) {
        swr = values.swr();
      } else {
        matched = true;
        warnings.add(
            "RF net '" + netName + "': no SWR was given; a matched load (SWR 1) was assumed.");
      }
      swrUsed = swr;
      double gamma = (swr - 1.0) / (swr + 1.0);
      calculatedCurrent = Math.sqrt(values.powerWatt() / values.impedanceOhm()) * (1.0 + gamma);
      calculatedVoltage =
          Math.sqrt(2.0 * values.powerWatt() * values.impedanceOhm()) * (1.0 + gamma);
    }

    Double current = values.currentAmpere();
    boolean currentCalculated = false;
    if (current == null && calculatedCurrent != null) {
      current = calculatedCurrent;
      currentCalculated = true;
    } else if (current != null
        && calculatedCurrent != null
        && current + 1.0e-9 < calculatedCurrent) {
      warnings.add(
          "RF net '"
              + netName
              + "': entered current "
              + format(current)
              + " A is lower than the calculated worst-case current "
              + format(calculatedCurrent)
              + " A. The entered current is used.");
    }

    Double voltage = values.peakVoltageVolt();
    boolean voltageCalculated = false;
    if (voltage == null && calculatedVoltage != null) {
      voltage = calculatedVoltage;
      voltageCalculated = true;
    } else if (voltage == null
        && values.powerWatt() == null
        && values.currentAmpere() != null
        && values.impedanceOhm() != null) {
      // The entered current is already the worst case; SWR is not applied again.
      voltage = Math.sqrt(2.0) * values.currentAmpere() * values.impedanceOhm();
      voltageCalculated = true;
    } else if (voltage != null
        && calculatedVoltage != null
        && voltage + 1.0e-9 < calculatedVoltage) {
      warnings.add(
          "RF net '"
              + netName
              + "': entered peak voltage "
              + format(voltage)
              + " V is lower than the calculated peak voltage "
              + format(calculatedVoltage)
              + " V. The entered voltage is used.");
    }

    return new Result(
        current, voltage, swrUsed, matched, currentCalculated, voltageCalculated, warnings);
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }
}
