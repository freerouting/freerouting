package app.freerouting.rules;

import java.io.Serializable;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Thread-safe registry of {@link MatchedLengthGroup} constraints on a board, keyed
 * case-insensitively by group name while preserving insertion order.
 */
public class MatchedLengthGroups implements Serializable {

  private static final long serialVersionUID = 1L;

  private final Map<String, MatchedLengthGroup> groupsByName = new LinkedHashMap<>();

  /** Creates an empty MatchedLengthGroups registry. */
  public MatchedLengthGroups() {}

  /** Registers or replaces a matched-length group. */
  public synchronized void add(MatchedLengthGroup group) {
    Objects.requireNonNull(group, "group cannot be null");
    this.groupsByName.put(toKey(group.name()), group);
  }

  /** Retrieves a matched-length group by name (case-insensitive), or {@code null}. */
  public synchronized MatchedLengthGroup get(String name) {
    String key = toKey(name);
    return (key != null) ? this.groupsByName.get(key) : null;
  }

  /** Removes a matched-length group by name. */
  public synchronized MatchedLengthGroup remove(String name) {
    String key = toKey(name);
    return (key != null) ? this.groupsByName.remove(key) : null;
  }

  /** Returns an unmodifiable snapshot of all registered groups in declaration order. */
  public synchronized Collection<MatchedLengthGroup> all() {
    return List.copyOf(this.groupsByName.values());
  }

  /** Returns the number of registered groups. */
  public synchronized int count() {
    return this.groupsByName.size();
  }

  /** Returns true if no matched-length groups are registered. */
  public synchronized boolean isEmpty() {
    return this.groupsByName.isEmpty();
  }

  /** Clears all registered groups. */
  public synchronized void clear() {
    this.groupsByName.clear();
  }

  private static String toKey(String name) {
    if (name == null) {
      return null;
    }
    String trimmed = name.trim();
    return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
  }
}
