package app.freerouting.rules;

import java.io.Serializable;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe collection and bidirectional index for differential signal pairs on a board.
 *
 * <p>Enables O(1) lookups by common base name, by Net reference, or by net number.
 */
public class DifferentialPairs implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Primary storage keyed by base name to preserve insertion order. */
  private Map<String, DifferentialPair> pairsByName = new LinkedHashMap<>();

  /** Fast index mapping net numbers to their differential pair. */
  private Map<Integer, DifferentialPair> pairsByNetNumber = new HashMap<>();

  /** Base names explicitly excluded by the user to prevent auto-detection resurrection. */
  private Set<String> excludedBaseNames = new HashSet<>();

  /** Net pairs explicitly excluded by the user. */
  private Set<String> excludedNetPairs = new HashSet<>();

  /** Creates an empty DifferentialPairs collection. */
  public DifferentialPairs() {}

  private void readObject(java.io.ObjectInputStream stream)
      throws java.io.IOException, ClassNotFoundException {
    stream.defaultReadObject();
    if (this.pairsByName == null) {
      this.pairsByName = new LinkedHashMap<>();
    }
    if (this.pairsByNetNumber == null) {
      this.pairsByNetNumber = new HashMap<>();
    }
    if (this.excludedBaseNames == null) {
      this.excludedBaseNames = new HashSet<>();
    }
    if (this.excludedNetPairs == null) {
      this.excludedNetPairs = new HashSet<>();
    }
  }

  /**
   * Adds a differential pair to this registry, or updates constraints if a pair with the same base
   * name and nets is already registered.
   *
   * @param pair the differential pair to add
   * @throws NullPointerException if {@code pair} is null
   * @throws IllegalArgumentException if either net or the base name is already registered with
   *     different nets
   */
  public synchronized void add(DifferentialPair pair) {
    Objects.requireNonNull(pair, "pair cannot be null");

    String key = pair.baseName();
    DifferentialPair existingByName = get(key);
    if (existingByName != null && !hasSameIdentity(existingByName, pair)) {
      throw new IllegalArgumentException(
          "Differential pair "
              + pair.baseName()
              + " is already registered with different nets ("
              + existingByName.positiveNet().name
              + ", "
              + existingByName.negativeNet().name
              + ")");
    }
    if (existingByName != null && !existingByName.baseName().equals(key)) {
      // Remove the differently-cased key so pairsByName never holds duplicate entries.
      this.pairsByName.remove(existingByName.baseName());
    }

    checkNetAvailability(pair.positiveNet(), pair);
    checkNetAvailability(pair.negativeNet(), pair);

    this.excludedBaseNames.remove(key.toLowerCase(Locale.ROOT));
    if (pair.positiveNet() != null && pair.negativeNet() != null) {
      this.excludedNetPairs.remove(netPairKey(pair.positiveNet(), pair.negativeNet()));
    }

    this.pairsByName.put(key, pair);
    indexSubnets(pair.positiveNet(), pair);
    indexSubnets(pair.negativeNet(), pair);
  }

  private static boolean hasSameIdentity(DifferentialPair a, DifferentialPair b) {
    if (a == null || b == null) {
      return false;
    }
    boolean baseMatch = a.baseName().equalsIgnoreCase(b.baseName());
    boolean posMatch =
        a.positiveNet() != null
            && b.positiveNet() != null
            && (a.positiveNet().netNumber == b.positiveNet().netNumber
                || a.positiveNet().name.equalsIgnoreCase(b.positiveNet().name));
    boolean negMatch =
        a.negativeNet() != null
            && b.negativeNet() != null
            && (a.negativeNet().netNumber == b.negativeNet().netNumber
                || a.negativeNet().name.equalsIgnoreCase(b.negativeNet().name));
    return baseMatch && posMatch && negMatch;
  }

  private void checkNetAvailability(Net net, DifferentialPair pair) {
    if (net == null) {
      return;
    }
    DifferentialPair existing = pairsByNetNumber.get(net.netNumber);
    if (existing != null && !hasSameIdentity(existing, pair)) {
      throw new IllegalArgumentException(
          "Net " + net.name + " is already registered in pair " + existing.baseName());
    }
    if (net.netList != null) {
      for (Net subnet : net.netList.get(net.name)) {
        DifferentialPair existingSub = pairsByNetNumber.get(subnet.netNumber);
        if (existingSub != null && !hasSameIdentity(existingSub, pair)) {
          throw new IllegalArgumentException(
              "Net " + subnet.name + " is already registered in pair " + existingSub.baseName());
        }
      }
    }
  }

  private void indexSubnets(Net net, DifferentialPair pair) {
    if (net == null) {
      return;
    }
    this.pairsByNetNumber.put(net.netNumber, pair);
    if (net.netList != null) {
      for (Net subnet : net.netList.get(net.name)) {
        this.pairsByNetNumber.put(subnet.netNumber, pair);
      }
    }
  }

  private void removeSubnets(Net net) {
    if (net == null) {
      return;
    }
    this.pairsByNetNumber.remove(net.netNumber);
    if (net.netList != null) {
      for (Net subnet : net.netList.get(net.name)) {
        this.pairsByNetNumber.remove(subnet.netNumber);
      }
    }
  }

  /**
   * Retrieves a differential pair by its base name (case-insensitive).
   *
   * @param baseName the base name to search for
   * @return matching DifferentialPair, or null if not found
   */
  public synchronized DifferentialPair get(String baseName) {
    if (baseName == null) {
      return null;
    }
    DifferentialPair exact = this.pairsByName.get(baseName);
    if (exact != null) {
      return exact;
    }
    // Case-insensitive fallback for loose lookups
    for (Map.Entry<String, DifferentialPair> entry : this.pairsByName.entrySet()) {
      if (entry.getKey().equalsIgnoreCase(baseName)) {
        return entry.getValue();
      }
    }
    return null;
  }

  /**
   * Finds the differential pair containing the given net.
   *
   * @param net the net to search for
   * @return the DifferentialPair containing {@code net}, or null if single-ended
   */
  public synchronized DifferentialPair findForNet(Net net) {
    if (net == null) {
      return null;
    }
    return findForNet(net.netNumber);
  }

  /**
   * Finds the differential pair containing the net with the given net number.
   *
   * @param netNumber the net number to search for
   * @return the DifferentialPair containing the net, or null if single-ended
   */
  public synchronized DifferentialPair findForNet(int netNumber) {
    return this.pairsByNetNumber.get(netNumber);
  }

  /**
   * Returns true if {@code netNumber} belongs to a differential pair with an active coupled spacing
   * constraint ({@code coupledSpacing > 0}).
   */
  public synchronized boolean isCoupledNet(int netNumber) {
    DifferentialPair pair = this.pairsByNetNumber.get(netNumber);
    return pair != null && pair.hasCoupledSpacing();
  }

  /**
   * Removes the given differential pair from the registry.
   *
   * @param pair the pair to remove
   * @return true if the pair was present and removed, false otherwise
   */
  public synchronized boolean remove(DifferentialPair pair) {
    if (pair == null) {
      return false;
    }
    String key = pair.baseName();
    DifferentialPair existing = this.pairsByName.get(key);
    if (existing != null && hasSameIdentity(existing, pair)) {
      this.pairsByName.remove(key);
      removeSubnets(existing.positiveNet());
      removeSubnets(existing.negativeNet());
      this.excludedBaseNames.add(key.toLowerCase(Locale.ROOT));
      if (existing.positiveNet() != null && existing.negativeNet() != null) {
        this.excludedNetPairs.add(netPairKey(existing.positiveNet(), existing.negativeNet()));
      }
      return true;
    }
    return false;
  }

  /**
   * Explicitly excludes a differential pair (even if it has not yet been registered) so automatic
   * detection will not resurrect it. Removes any matching currently registered pair as well.
   *
   * @param baseName logical base name to suppress (may be {@code null})
   * @param net1 positive or first net (may be {@code null})
   * @param net2 negative or second net (may be {@code null})
   * @return {@code true} if a new exclusion was recorded or an existing registered pair was removed
   */
  public synchronized boolean exclude(String baseName, Net net1, Net net2) {
    boolean changed = false;
    if (baseName != null && !baseName.isBlank()) {
      changed |= this.excludedBaseNames.add(baseName.trim().toLowerCase(Locale.ROOT));
      DifferentialPair existing = get(baseName);
      if (existing != null) {
        this.pairsByName.remove(existing.baseName());
        removeSubnets(existing.positiveNet());
        removeSubnets(existing.negativeNet());
        if (existing.positiveNet() != null && existing.negativeNet() != null) {
          this.excludedNetPairs.add(netPairKey(existing.positiveNet(), existing.negativeNet()));
        }
        changed = true;
      }
    }
    if (net1 != null && net2 != null) {
      String pairKey = netPairKey(net1, net2);
      if (!pairKey.isEmpty()) {
        changed |= this.excludedNetPairs.add(pairKey);
      }
      DifferentialPair existingByNet = findForNet(net1);
      if (existingByNet != null && existingByNet.contains(net2)) {
        this.pairsByName.remove(existingByNet.baseName());
        removeSubnets(existingByNet.positiveNet());
        removeSubnets(existingByNet.negativeNet());
        this.excludedBaseNames.add(existingByNet.baseName().toLowerCase(Locale.ROOT));
        changed = true;
      }
    }
    return changed;
  }

  /**
   * Checks whether the given base name or net pair has been explicitly excluded by the user,
   * preventing automatic re-detection.
   */
  public synchronized boolean isExcluded(String baseName, Net net1, Net net2) {
    if (baseName != null && this.excludedBaseNames.contains(baseName.toLowerCase(Locale.ROOT))) {
      return true;
    }
    return net1 != null && net2 != null && this.excludedNetPairs.contains(netPairKey(net1, net2));
  }

  /** Clears all exclusion records, allowing auto-detection to scan all nets again. */
  public synchronized void clearExcluded() {
    this.excludedBaseNames.clear();
    this.excludedNetPairs.clear();
  }

  /** Returns an unmodifiable snapshot of excluded base names. */
  public synchronized Set<String> getExcludedBaseNames() {
    return Set.copyOf(this.excludedBaseNames);
  }

  private static String netPairKey(Net a, Net b) {
    if (a == null || b == null) {
      return "";
    }
    String nameA = a.name != null ? a.name.toLowerCase(Locale.ROOT) : String.valueOf(a.netNumber);
    String nameB = b.name != null ? b.name.toLowerCase(Locale.ROOT) : String.valueOf(b.netNumber);
    return (nameA.compareTo(nameB) <= 0) ? nameA + "<->" + nameB : nameB + "<->" + nameA;
  }

  /** Returns an unmodifiable snapshot collection of all registered differential pairs. */
  public synchronized Collection<DifferentialPair> all() {
    return List.copyOf(this.pairsByName.values());
  }

  /** Returns the total count of registered differential pairs. */
  public synchronized int count() {
    return this.pairsByName.size();
  }

  /** Returns true if no differential pairs are registered. */
  public synchronized boolean isEmpty() {
    return this.pairsByName.isEmpty();
  }

  /** Clears all differential pairs from the registry. */
  public synchronized void clear() {
    this.pairsByName.clear();
    this.pairsByNetNumber.clear();
  }
}
