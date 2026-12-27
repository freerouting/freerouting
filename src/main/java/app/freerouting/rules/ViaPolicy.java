package app.freerouting.rules;

/**
 * Immutable policy bundle governing which partial-span and HDI via technologies are enabled on a
 * board of {@code layerCount} layers.
 */
public record ViaPolicy(
    boolean blindViasAllowed,
    boolean buriedViasAllowed,
    boolean microviasAllowed,
    boolean stackedMicroviasAllowed,
    int layerCount) {

  /**
   * Returns a policy enabling all via kinds permitted by {@code layerCount} (staggered microvias).
   */
  public static ViaPolicy allowAll(int layerCount) {
    return new ViaPolicy(true, true, true, false, layerCount);
  }
}
