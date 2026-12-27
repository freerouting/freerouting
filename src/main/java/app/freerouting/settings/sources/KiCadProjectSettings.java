package app.freerouting.settings.sources;

import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsSource;

/**
 * Router settings taken from a KiCad project file ({@code .kicad_pro}): the larger of its minimum
 * track width and minimum connection width becomes {@code neck_width_um}, the narrowest trace the
 * router may use. A board of KiCad 5 or earlier, which has no project file, gives its {@code (setup
 * (trace_min ...))} instead (see {@link KiCadProject#fromBoardSetup}). The copper to edge clearance
 * and the hole clearance are those that the KiCad DRC checks: of the project, else the defaults of
 * KiCad. It ranks above the DSN file, which does not carry that minimum, and below every setting
 * the user gives (CLI, environment, GUI, API), so an explicit {@code --router.neck_width_um} still
 * wins (and so does an explicit clearance).
 */
public class KiCadProjectSettings implements SettingsSource {

  private static final int PRIORITY = 25;
  private final RouterSettings settings = new RouterSettings();
  private final String sourceName;

  /** Creates settings from a parsed {@link KiCadProject}. */
  public KiCadProjectSettings(KiCadProject project) {
    this.sourceName = project.sourceName();
    if (project.narrowestTraceWidthUm() != null) {
      this.settings.neckWidthUm = project.narrowestTraceWidthUm();
    }
    this.settings.copperToEdgeClearanceUm = project.copperEdgeClearanceUm();
    this.settings.holeClearanceUm = project.holeClearanceUm();
    if (project.allowBlindBuriedVias() != null) {
      this.settings.autorouter.blindViasAllowed = project.allowBlindBuriedVias();
      this.settings.autorouter.buriedViasAllowed = project.allowBlindBuriedVias();
      this.settings.autorouter.microviasAllowed = project.allowBlindBuriedVias();
    }
    if (project.microviaSizeUm() != null) {
      this.settings.autorouter.microviaDiameterUm = project.microviaSizeUm();
    }
    if (project.microviaDrillUm() != null) {
      this.settings.autorouter.microviaDrillUm = project.microviaDrillUm();
    }
  }

  @Override
  public RouterSettings getSettings() {
    return settings;
  }

  @Override
  public String getSourceName() {
    return "KiCad project file: " + sourceName;
  }

  @Override
  public int getPriority() {
    return PRIORITY;
  }
}
