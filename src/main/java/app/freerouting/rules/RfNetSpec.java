package app.freerouting.rules;

import java.io.Serializable;

/**
 * Impedance, frequency, current, power, SWR and peak voltage of an RF net. Each field is null when
 * that quantity is unknown. The stored numbers do not record whether they came from a name, a file
 * or a GUI.
 *
 * @param frequencyHz frequency in hertz, or {@code null}
 * @param impedanceOhm characteristic impedance in ohms, or {@code null}
 * @param currentAmpere RMS current in ampere, or {@code null}
 * @param powerWatt continuous forward power in watts, or {@code null}
 * @param swr worst-case standing-wave ratio, or {@code null}
 * @param peakVoltageVolt peak voltage in volts, or {@code null}
 */
public record RfNetSpec(
    Double frequencyHz,
    Double impedanceOhm,
    Double currentAmpere,
    Double powerWatt,
    Double swr,
    Double peakVoltageVolt)
    implements Serializable {

  private static final long serialVersionUID = 2L;

  /** Spec with no RF quantities. */
  public static final RfNetSpec EMPTY = new RfNetSpec(null, null, null, null, null, null);

  /** Returns {@code true} when at least one quantity is present. */
  public boolean hasAnyValue() {
    return frequencyHz != null
        || impedanceOhm != null
        || currentAmpere != null
        || powerWatt != null
        || swr != null
        || peakVoltageVolt != null;
  }

  /**
   * Returns a spec whose quantities come from {@code preferred} when that spec has them, otherwise
   * from {@code fallback}.
   */
  public static RfNetSpec prefer(RfNetSpec preferred, RfNetSpec fallback) {
    RfNetSpec first = preferred != null ? preferred : EMPTY;
    RfNetSpec second = fallback != null ? fallback : EMPTY;
    return new RfNetSpec(
        first.frequencyHz != null ? first.frequencyHz : second.frequencyHz,
        first.impedanceOhm != null ? first.impedanceOhm : second.impedanceOhm,
        first.currentAmpere != null ? first.currentAmpere : second.currentAmpere,
        first.powerWatt != null ? first.powerWatt : second.powerWatt,
        first.swr != null ? first.swr : second.swr,
        first.peakVoltageVolt != null ? first.peakVoltageVolt : second.peakVoltageVolt);
  }
}
