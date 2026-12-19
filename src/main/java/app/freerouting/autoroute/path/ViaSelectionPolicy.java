package app.freerouting.autoroute.path;

import app.freerouting.core.library.Padstack;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaKind;
import app.freerouting.rules.ViaPolicy;
import app.freerouting.rules.ViaRule;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Deterministic filtering and ordering of {@link ViaInfo} candidates shared by headless
 * autorouting, interactive routing, and fanout checks.
 *
 * <p>Callers remain responsible for board-specific placement validation (such as {@code
 * ForcedViaInserter.check} or interactive {@code board.forcedVia}).
 */
public final class ViaSelectionPolicy {

  private ViaSelectionPolicy() {}

  /**
   * Backwards-compatible overload that enables blind vias whenever the padstack's board layer count
   * permits them ({@code >= 3}).
   */
  public static List<ViaInfo> orderedCandidates(
      ViaRule rule,
      int fromLayer,
      int toLayer,
      boolean buriedViasAllowed,
      Integer preferredFromLayer,
      Integer preferredToLayer,
      ToIntFunction<ViaInfo> costEvaluator) {
    return orderedCandidates(
        rule,
        fromLayer,
        toLayer,
        true,
        buriedViasAllowed,
        Integer.MAX_VALUE,
        preferredFromLayer,
        preferredToLayer,
        costEvaluator);
  }

  /**
   * Returns eligible {@link ViaInfo} candidates from {@code rule} covering {@code [fromLayer,
   * toLayer]}, sorted by:
   *
   * <ol>
   *   <li>Exact match to {@code (preferredFromLayer, preferredToLayer)} when supplied,
   *   <li>Lowest routing cost from {@code costEvaluator} when supplied,
   *   <li>Tightest layer span ({@code toLayer - fromLayer} ascending),
   *   <li>Original {@link ViaRule} declaration order.
   * </ol>
   */
  public static List<ViaInfo> orderedCandidates(
      ViaRule rule,
      int fromLayer,
      int toLayer,
      boolean blindViasAllowed,
      boolean buriedViasAllowed,
      int layerCount,
      Integer preferredFromLayer,
      Integer preferredToLayer,
      ToIntFunction<ViaInfo> costEvaluator) {
    return orderedCandidates(
        rule,
        fromLayer,
        toLayer,
        new ViaPolicy(blindViasAllowed, buriedViasAllowed, true, false, layerCount),
        preferredFromLayer,
        preferredToLayer,
        costEvaluator);
  }

  /**
   * Returns eligible {@link ViaInfo} candidates from {@code rule} covering {@code [fromLayer,
   * toLayer]} under {@code policy}, sorted by:
   *
   * <ol>
   *   <li>Exact match to {@code (preferredFromLayer, preferredToLayer)} when supplied,
   *   <li>Lowest routing cost from {@code costEvaluator} when supplied,
   *   <li>Tightest layer span ({@code toLayer - fromLayer} ascending),
   *   <li>Original {@link ViaRule} declaration order.
   * </ol>
   */
  public static List<ViaInfo> orderedCandidates(
      ViaRule rule,
      int fromLayer,
      int toLayer,
      ViaPolicy policy,
      Integer preferredFromLayer,
      Integer preferredToLayer,
      ToIntFunction<ViaInfo> costEvaluator) {
    if (rule == null || rule.viaCount() == 0) {
      return List.of();
    }
    ViaPolicy effectivePolicy = policy != null ? policy : ViaPolicy.allowAll(Integer.MAX_VALUE);
    int minLayer = Math.min(fromLayer, toLayer);
    int maxLayer = Math.max(fromLayer, toLayer);
    boolean hasPreferredSpan = preferredFromLayer != null && preferredToLayer != null;

    record RankedCandidate(ViaInfo via, int spanMismatch, int cost, int spanWidth, int ruleIndex) {}

    List<RankedCandidate> ranked = new ArrayList<>(rule.viaCount());
    for (int i = 0; i < rule.viaCount(); i++) {
      ViaInfo candidate = rule.getVia(i);
      if (candidate == null || candidate.getPadstack() == null) {
        continue;
      }
      Padstack padstack = candidate.getPadstack();
      if (padstack.fromLayer() > minLayer || padstack.toLayer() < maxLayer) {
        continue;
      }
      int effectiveLayerCount =
          effectivePolicy.layerCount() == Integer.MAX_VALUE
              ? padstack.boardLayerCount()
              : effectivePolicy.layerCount();
      ViaPolicy rowPolicy =
          effectiveLayerCount == effectivePolicy.layerCount()
              ? effectivePolicy
              : new ViaPolicy(
                  effectivePolicy.blindViasAllowed(),
                  effectivePolicy.buriedViasAllowed(),
                  effectivePolicy.microviasAllowed(),
                  effectivePolicy.stackedMicroviasAllowed(),
                  effectiveLayerCount);
      if (!ViaKind.classify(padstack).isAllowed(rowPolicy)) {
        continue;
      }
      int spanMismatch =
          hasPreferredSpan
                  && padstack.fromLayer() == preferredFromLayer
                  && padstack.toLayer() == preferredToLayer
              ? 0
              : 1;
      int cost = costEvaluator != null ? costEvaluator.applyAsInt(candidate) : 0;
      int spanWidth = padstack.toLayer() - padstack.fromLayer();
      ranked.add(new RankedCandidate(candidate, spanMismatch, cost, spanWidth, i));
    }

    ranked.sort(
        Comparator.comparingInt(RankedCandidate::spanMismatch)
            .thenComparingInt(RankedCandidate::cost)
            .thenComparingInt(RankedCandidate::spanWidth)
            .thenComparingInt(RankedCandidate::ruleIndex));

    List<ViaInfo> result = new ArrayList<>(ranked.size());
    for (RankedCandidate item : ranked) {
      result.add(item.via());
    }
    return result;
  }
}
