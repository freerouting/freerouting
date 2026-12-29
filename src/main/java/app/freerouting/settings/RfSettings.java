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

  /** When {@code true}, raise clearances from the RF peak voltage. */
  @SerializedName("apply_voltage_clearance")
  public Boolean applyVoltageClearance;

  /**
   * Outer-layer coating for the voltage spacing table: {@code none} (uncoated) or {@code polymer}.
   * Ordinary solder mask is not a permanent polymer coating.
   */
  @SerializedName("outer_layer_coating")
  public String outerLayerCoating;

  /** Multiplier applied to the voltage spacing. Values below 1 are treated as 1. */
  @SerializedName("voltage_clearance_factor")
  public Double voltageClearanceFactor;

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
