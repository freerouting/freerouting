package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;

/**
 * RF setup options. Fields are nullable so {@code SettingsMerger} can tell an explicit value from
 * "no opinion". Defaults live only in {@link app.freerouting.settings.sources.DefaultSettings}.
 */
public class RfSettings implements Serializable, Cloneable {

  /** When {@code true}, set RF trace widths from the stackup and the net impedance. */
  @SerializedName("derive_widths_from_stackup")
  public Boolean deriveWidthsFromStackup;

  /** Temperature rise in degrees Celsius used by the current estimate. */
  @SerializedName("max_temperature_rise_c")
  public Double maxTemperatureRiseC;

  /** No-arg constructor required for deserialisation and {@link #clone()}. */
  public RfSettings() {}

  /** Creates a shallow copy of these RF settings. */
  @Override
  public RfSettings clone() {
    try {
      return (RfSettings) super.clone();
    } catch (CloneNotSupportedException e) {
      throw new AssertionError("Clone not supported", e);
    }
  }
}
