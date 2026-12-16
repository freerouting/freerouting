package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;

/** Feature toggles controlling optional Freerouting capabilities. */
public class FeatureFlagsSettings implements Serializable {

  /** Whether multi-threaded operations are enabled. Default is false. */
  @SerializedName("multi_threading")
  public boolean multiThreading;

  /** Whether inspection mode is enabled. */
  @SerializedName("inspection_mode")
  public boolean inspectionMode;

  /** Whether the additional menu is shown. */
  @SerializedName(
      value = "other_menu",
      alternate = {"otherMenu"})
  public boolean otherMenu;

  /** Whether completed jobs may be saved. */
  @SerializedName("save_jobs")
  public boolean saveJobs;

  /**
   * Whether offline mode is enabled. When {@code true}, Freerouting makes no outbound network
   * requests (disabling telemetry, version checks, and external calls).
   */
  @SerializedName("offline_mode")
  public boolean offlineMode;

  /**
   * Whether the KiCad files named like a DSN design and lying next to it ({@code
   * <boardname>.kicad_pro}, {@code .kicad_dru}, {@code .kicad_pcb}) are loaded when they are not
   * given with the -de command line argument. Applies to the command line and to the GUI only: the
   * API and the MCP server always route the files they are given, and nothing else. Default is
   * false.
   */
  @SerializedName("load_adjacent_files")
  public boolean loadAdjacentFiles;
}
