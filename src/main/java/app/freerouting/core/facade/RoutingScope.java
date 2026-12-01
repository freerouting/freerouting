package app.freerouting.core.facade;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Immutable routing scope restricting headless autorouting to a subset of nets and/or components.
 *
 * <p>When {@code includeNetNames} and {@code includeComponentRefs} are both empty, the scope is
 * unrestricted and the entire board is routed. Otherwise, only nets matching {@code
 * includeNetNames} or connected to pins of components in {@code includeComponentRefs} are routed;
 * all other nets are ignored by the autorouter and, when {@code lockUnscopedTraces} is {@code
 * true}, their existing traces and vias are locked as fixed obstacles.
 *
 * @param includeNetNames net names to include in routing (empty if not filtering by net name)
 * @param includeComponentRefs component reference designators whose connected nets should be
 *     included in routing (empty if not filtering by component)
 * @param lockUnscopedTraces whether existing traces and vias belonging to unscoped nets should be
 *     locked as user-fixed obstacles (defaults to {@code true})
 */
public record RoutingScope(
    Set<String> includeNetNames, Set<String> includeComponentRefs, boolean lockUnscopedTraces) {

  /** Defensively copies sets and strips null/blank entries to preserve immutability. */
  public RoutingScope {
    includeNetNames = sanitizeSet(includeNetNames);
    includeComponentRefs = sanitizeSet(includeComponentRefs);
  }

  /** Returns {@code true} if no net or component restrictions are configured. */
  public boolean isUnrestricted() {
    return includeNetNames.isEmpty() && includeComponentRefs.isEmpty();
  }

  /** Returns an unrestricted scope that routes the entire board. */
  public static RoutingScope all() {
    return new RoutingScope(Set.of(), Set.of(), true);
  }

  /** Creates a scope restricting routing to the given net names (locking unscoped traces). */
  public static RoutingScope forNets(Collection<String> netNames) {
    return new RoutingScope(
        netNames != null ? new LinkedHashSet<>(netNames) : Set.of(), Set.of(), true);
  }

  /** Creates a scope restricting routing to the given net names (locking unscoped traces). */
  public static RoutingScope forNets(String... netNames) {
    Set<String> set = new LinkedHashSet<>();
    if (netNames != null) {
      Collections.addAll(set, netNames);
    }
    return new RoutingScope(set, Set.of(), true);
  }

  /**
   * Creates a scope restricting routing to nets connected to the given component references
   * (locking unscoped traces).
   */
  public static RoutingScope forComponents(Collection<String> componentRefs) {
    return new RoutingScope(
        Set.of(), componentRefs != null ? new LinkedHashSet<>(componentRefs) : Set.of(), true);
  }

  /**
   * Creates a scope restricting routing to nets connected to the given component references
   * (locking unscoped traces).
   */
  public static RoutingScope forComponents(String... componentRefs) {
    Set<String> set = new LinkedHashSet<>();
    if (componentRefs != null) {
      Collections.addAll(set, componentRefs);
    }
    return new RoutingScope(Set.of(), set, true);
  }

  /** Creates a new builder for {@link RoutingScope}. */
  public static Builder builder() {
    return new Builder();
  }

  private static Set<String> sanitizeSet(Set<String> input) {
    if (input == null || input.isEmpty()) {
      return Set.of();
    }
    Set<String> cleaned = new LinkedHashSet<>();
    for (String entry : input) {
      if (entry != null && !entry.isBlank()) {
        cleaned.add(entry.trim());
      }
    }
    return Collections.unmodifiableSet(cleaned);
  }

  /** Fluent builder for {@link RoutingScope}. */
  public static final class Builder {
    private final Set<String> includeNetNames = new LinkedHashSet<>();
    private final Set<String> includeComponentRefs = new LinkedHashSet<>();
    private boolean lockUnscopedTraces = true;

    /** Adds net names to include in the routing scope. */
    public Builder includeNetNames(Collection<String> netNames) {
      if (netNames != null) {
        this.includeNetNames.addAll(netNames);
      }
      return this;
    }

    /** Adds net names to include in the routing scope. */
    public Builder includeNetNames(String... netNames) {
      if (netNames != null) {
        Collections.addAll(this.includeNetNames, netNames);
      }
      return this;
    }

    /** Adds component reference designators whose connected nets should be included in scope. */
    public Builder includeComponentRefs(Collection<String> componentRefs) {
      if (componentRefs != null) {
        this.includeComponentRefs.addAll(componentRefs);
      }
      return this;
    }

    /** Adds component reference designators whose connected nets should be included in scope. */
    public Builder includeComponentRefs(String... componentRefs) {
      if (componentRefs != null) {
        Collections.addAll(this.includeComponentRefs, componentRefs);
      }
      return this;
    }

    /**
     * Sets whether existing traces and vias on unscoped nets are locked as user-fixed obstacles.
     * Defaults to {@code true}.
     */
    public Builder lockUnscopedTraces(boolean lockUnscopedTraces) {
      this.lockUnscopedTraces = lockUnscopedTraces;
      return this;
    }

    /** Builds the immutable {@link RoutingScope}. */
    public RoutingScope build() {
      return new RoutingScope(includeNetNames, includeComponentRefs, lockUnscopedTraces);
    }
  }
}
