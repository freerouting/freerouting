package app.freerouting.settings;

import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Central class responsible for merging router settings from multiple sources into a single,
 * resolved {@link RouterSettings} instance.
 *
 * <h2>How merging works</h2>
 *
 * <p>Sources are sorted by ascending priority and applied one on top of another. {@link
 * app.freerouting.settings.sources.DefaultSettings} (priority 0) always provides the initial base.
 * Every subsequent source calls {@link RouterSettings#applyNewValuesFrom}, which delegates to
 * {@link app.freerouting.util.ReflectionUtil#copyFields}. That method iterates the public,
 * non-static fields of the incoming {@code RouterSettings} object and copies a field into the
 * target <em>only when the source value is non-null and not equal to the field's Java default
 * value</em>.
 *
 * <h2>Why all {@code RouterSettings} fields must be nullable (no default initializers)</h2>
 *
 * <p>The null-check inside {@code copyFields} is the sole mechanism that distinguishes "this source
 * intentionally sets a value" from "this source has no opinion about this field". If a field were
 * initialised to a non-null default (e.g. {@code public Integer maxPasses = 9999;}), every source's
 * {@code RouterSettings} object would carry that default, and the merger would treat it as an
 * intentional override — meaning a low-priority source (e.g. the JSON file) would silently override
 * a higher-priority source (e.g. the API) whenever the user left that setting unspecified. Keeping
 * all fields as {@code null} by default ensures that only fields explicitly populated by a source
 * can win at merge time.
 *
 * <h2>Priority order</h2>
 *
 * <ol>
 *   <li>Default settings (priority 0) — lowest priority, applied first as the base
 *   <li>JSON file settings (priority 10) — {@code freerouting.json} in user-data folder
 *   <li>DSN file settings (priority 20) — metadata extracted from the Specctra design file
 *   <li>KiCad project file settings (priority 25) — the minimum track width of the project file
 *       given with the design
 *   <li>SES file settings (priority 30) — metadata from Specctra session files
 *   <li>RULES file settings (priority 40) — explicit routing-rule overrides
 *   <li>Environment variables (priority 55) — {@code FREEROUTING__ROUTER__*} env vars
 *   <li>CLI settings (priority 60) — {@code --router.*} command-line arguments
 *   <li>GUI settings (priority 65) — {@code WorkspaceSettings} (a {@code GuiSettingsSource}
 *       subclass) in GUI mode; a plain {@code GuiSettingsSource} placeholder before board load;
 *       absent in headless mode. The concrete {@code WorkspaceSettings} singleton is registered
 *       here by {@code GuiBoardManager} immediately after each board load so that every subsequent
 *       {@link #merge()} call reflects the live user-controlled state.
 *   <li>API settings (priority 70) — highest priority, supplied by a REST API caller
 * </ol>
 *
 * <h2>Adding a new source</h2>
 *
 * <p>Implement {@link SettingsSource}, choose a priority that fits the desired override order, and
 * register the instance via {@link #addOrReplaceSources(SettingsSource...)} before calling {@link
 * #merge()}. Remember that the {@code RouterSettings} object returned by the new source must only
 * populate fields that the source actually provides; all other fields must remain {@code null}.
 */
public class SettingsMerger implements Cloneable {

  private final List<SettingsSource> sources = new ArrayList<>();

  /**
   * Creates a SettingsMerger with the specified list of settings sources.
   *
   * @param sources List of settings sources to merge
   */
  public SettingsMerger(SettingsSource... sources) {
    this.addOrReplaceSources(sources);
  }

  /**
   * Creates a SettingsMerger with the specified list of settings sources.
   *
   * @param sources List of settings sources to merge
   */
  public SettingsMerger(List<SettingsSource> sources) {
    this.addOrReplaceSources(sources);
  }

  /**
   * Adds or replaces settings sources in the merger.
   *
   * @param sources Variable number of settings sources
   */
  public void addOrReplaceSources(SettingsSource... sources) {
    addOrReplaceSources(List.of(sources));
  }

  /**
   * Adds or replaces settings sources in the merger.
   *
   * <p>A source is considered a replacement candidate if any of the following conditions hold:
   *
   * <ol>
   *   <li>The existing and new sources are the same class (exact match).
   *   <li>The existing source's class is a supertype of the new source's class — i.e. the new
   *       source is a more-specific subclass. This allows, for example, a {@code WorkspaceSettings}
   *       instance (a {@code GuiSettingsSource} subclass) to replace a plain {@code
   *       GuiSettingsSource} placeholder that was registered at startup before the board was
   *       loaded.
   * </ol>
   *
   * <p>If no replacement candidate is found the new source is appended.
   *
   * @param newSources List of new settings sources to add or replace
   */
  public void addOrReplaceSources(List<SettingsSource> newSources) {
    for (SettingsSource newSource : newSources) {
      boolean replaced = false;
      for (int i = 0; i < sources.size(); i++) {
        SettingsSource existingSource = sources.get(i);
        // Replace if same class OR if the existing class is a supertype of the new class
        // (allows a concrete subclass such as WorkspaceSettings to replace a base-class
        // placeholder such as sources.GuiSettingsSource that was registered before board load).
        if (existingSource.getClass().equals(newSource.getClass())
            || existingSource.getClass().isAssignableFrom(newSource.getClass())) {
          sources.set(i, newSource);
          replaced = true;
          break;
        }
      }
      if (!replaced) {
        sources.add(newSource);
      }
    }
  }

  /**
   * Removes the settings sources of the given class, for example the KiCad project of a design that
   * is no longer loaded.
   *
   * @param type the exact class of the sources to remove
   */
  public void removeSources(Class<? extends SettingsSource> type) {
    sources.removeIf(source -> source.getClass().equals(type));
  }

  /**
   * Merges router settings from multiple sources according to their priority.
   *
   * @return Merged RouterSettings object with all settings resolved
   */
  public RouterSettings merge() {
    if (sources == null || sources.isEmpty()) {
      FRLogger.warn("No settings sources provided, using defaults");
      return new RouterSettings();
    }

    // Sort sources by priority (lowest to highest)
    List<SettingsSource> sortedSources = new ArrayList<>(sources);
    sortedSources.sort(Comparator.comparingInt(SettingsSource::getPriority));

    FRLogger.debug("Merging settings from " + sortedSources.size() + " sources:");

    // The first non-null source (usually DefaultSettings) provides the base.
    RouterSettings mergedSettings = null;
    for (SettingsSource source : sortedSources) {
      RouterSettings sourceSettings = source.getSettings();

      if (sourceSettings == null) {
        FRLogger.debug(
            "  - "
                + source.getSourceName()
                + " (priority "
                + source.getPriority()
                + "): no settings");
        continue;
      }

      if (mergedSettings == null) {
        // First source provides the base settings
        mergedSettings = sourceSettings.clone();
        FRLogger.debug(
            "  - "
                + source.getSourceName()
                + " (priority "
                + source.getPriority()
                + "): base settings");
      } else {
        // Apply this source's settings on top of the merged settings
        int fieldsChanged = mergedSettings.applyNewValuesFrom(sourceSettings);
        FRLogger.debug(
            "  - "
                + source.getSourceName()
                + " (priority "
                + source.getPriority()
                + "): "
                + fieldsChanged
                + " fields changed");
      }
    }

    if (mergedSettings == null) {
      FRLogger.warn("No valid settings found in any source, using defaults");
      mergedSettings = new RouterSettings();
    }

    // Validate the merged settings
    mergedSettings.validate();

    FRLogger.debug("Settings merged successfully from " + sortedSources.size() + " source(s)");
    return mergedSettings;
  }

  @Override
  public SettingsMerger clone() {
    return new SettingsMerger(this.sources);
  }
}
