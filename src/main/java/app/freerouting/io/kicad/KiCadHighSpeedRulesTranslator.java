package app.freerouting.io.kicad;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.io.kicad.KiCadDesignRules.ConstraintBounds;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.DifferentialPairDetector;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Translates high-speed {@code .kicad_dru} constraints ({@code diff_pair_gap}, {@code
 * diff_pair_uncoupled}, {@code skew}, and {@code length}) onto {@link
 * app.freerouting.rules.BoardRules}.
 */
final class KiCadHighSpeedRulesTranslator {

  private KiCadHighSpeedRulesTranslator() {}

  static int apply(BasicBoard board, KiCadDesignRules designRules, List<String> warnings) {
    return apply(board, designRules, warnings, KiCadLayerNames.empty());
  }

  static int apply(
      BasicBoard board,
      KiCadDesignRules designRules,
      List<String> warnings,
      KiCadLayerNames layerNames) {
    if (board == null || board.rules == null || designRules == null) {
      return 0;
    }
    List<KiCadDesignRules.Rule> highSpeedRules =
        designRules.rules().stream().filter(r -> !r.highSpeedConstraints().isEmpty()).toList();
    if (highSpeedRules.isEmpty()) {
      return 0;
    }

    boolean needsDiffPairs =
        highSpeedRules.stream()
            .anyMatch(
                r ->
                    r.highSpeedConstraints().containsKey("diff_pair_gap")
                        || r.highSpeedConstraints().containsKey("diff_pair_uncoupled")
                        || r.highSpeedConstraints().containsKey("skew"));
    if (needsDiffPairs && board.rules.differentialPairs != null) {
      DifferentialPairDetector.detectAndRegister(board.rules);
    }

    int netCount = board.rules.nets.maxNetNumber();
    List<Net> orderedNets = new ArrayList<>(netCount);
    List<KiCadRuleCondition.Item> netItems = new ArrayList<>(netCount);
    for (int netNo = 1; netNo <= netCount; netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null) {
        continue;
      }
      orderedNets.add(net);
      boolean inDiffPair =
          board.rules.differentialPairs != null
              && board.rules.differentialPairs.findForNet(net) != null;
      netItems.add(
          new KiCadRuleCondition.Item(
              ItemType.TRACK,
              net.name != null ? net.name : "",
              kicadClassName(net.getNetClass()),
              null,
              null,
              false,
              null,
              null,
              inDiffPair));
    }

    int translated = 0;
    for (int ruleIndex = 0; ruleIndex < highSpeedRules.size(); ruleIndex++) {
      KiCadDesignRules.Rule rule = highSpeedRules.get(ruleIndex);
      String prefix = "rule '" + rule.name() + "': ";
      if (rule.ignored()) {
        warnings.add(prefix + "severity ignore: high-speed rule is skipped");
        continue;
      }
      if (!validateLayerScope(board, rule, prefix, warnings, layerNames)) {
        continue;
      }

      List<Net> matchedNets = matchNets(rule, orderedNets, netItems, prefix, warnings);
      if (matchedNets.isEmpty()) {
        continue;
      }

      boolean appliedAny = false;
      for (Map.Entry<String, ConstraintBounds> entry : rule.highSpeedConstraints().entrySet()) {
        String type = entry.getKey();
        ConstraintBounds bounds = entry.getValue();
        boolean appliedConstraint =
            switch (type) {
              case "diff_pair_gap" -> applyDiffPairGap(board, matchedNets, bounds);
              case "diff_pair_uncoupled" -> applyDiffPairUncoupled(board, matchedNets, bounds);
              case "length" -> applyLength(board, matchedNets, bounds, prefix, warnings);
              case "skew" ->
                  applySkew(board, rule, ruleIndex, matchedNets, bounds, prefix, warnings);
              default -> false;
            };
        appliedAny |= appliedConstraint;
      }
      if (appliedAny) {
        translated++;
      }
    }
    return translated;
  }

  private static boolean validateLayerScope(
      BasicBoard board,
      KiCadDesignRules.Rule rule,
      String prefix,
      List<String> warnings,
      KiCadLayerNames layerNames) {
    if (rule.layer() == null) {
      return true;
    }
    int layerCount = board.getLayerCount();
    int matchedLayers = 0;
    if ("outer".equalsIgnoreCase(rule.layer())) {
      matchedLayers = layerCount >= 2 ? 2 : layerCount;
    } else if ("inner".equalsIgnoreCase(rule.layer())) {
      matchedLayers = Math.max(0, layerCount - 2);
    } else {
      Pattern pattern = KiCadRuleCondition.wildcard(rule.layer());
      KiCadLayerNames names = layerNames == null ? KiCadLayerNames.empty() : layerNames;
      for (int layer = 0; layer < layerCount; layer++) {
        String boardName = board.layerStructure.layers[layer].name;
        String canonical = names.canonicalName(boardName);
        if (pattern.matcher(boardName).matches()
            || (canonical != null && pattern.matcher(canonical).matches())) {
          matchedLayers++;
        }
      }
    }
    if (matchedLayers == 0) {
      warnings.add(
          prefix + "layer '" + rule.layer() + "' is not a copper layer of the design, skipped");
      return false;
    }
    if (matchedLayers < layerCount) {
      warnings.add(
          prefix
              + "layer '"
              + rule.layer()
              + "' is applied board-wide (high-speed length, skew, and diff-pair rules are not"
              + " per-layer)");
    }
    return true;
  }

  private static List<Net> matchNets(
      KiCadDesignRules.Rule rule,
      List<Net> orderedNets,
      List<KiCadRuleCondition.Item> netItems,
      String prefix,
      List<String> warnings) {
    KiCadRuleCondition condition = rule.condition();
    if (condition == null) {
      return orderedNets;
    }
    List<Net> matched = new ArrayList<>();
    boolean sawUnknown = false;
    for (int i = 0; i < orderedNets.size(); i++) {
      Tri result = condition.evaluateSingle(netItems.get(i));
      if (result == Tri.TRUE) {
        matched.add(orderedNets.get(i));
      } else if (result == Tri.UNKNOWN) {
        sawUnknown = true;
      }
    }
    if (sawUnknown) {
      String reason =
          !condition.unsupportedParts().isEmpty()
              ? String.join(", ", condition.unsupportedParts())
              : "pair-scoped (B.*) or unknown condition";
      warnings.add(
          prefix
              + reason
              + " cannot be evaluated for high-speed rule (only exact matches applied)");
    }
    return matched;
  }

  private static boolean applyDiffPairGap(
      BasicBoard board, List<Net> matchedNets, ConstraintBounds bounds) {
    Double gapUm = firstNonNull(bounds.optUm(), bounds.minimumUm(), bounds.maxUm());
    if (gapUm == null || board.rules.differentialPairs == null) {
      return false;
    }
    double gapBoard = umToBoard(board, gapUm);
    Set<DifferentialPair> pairs = collectDiffPairs(board, matchedNets);
    if (pairs.isEmpty()) {
      return false;
    }
    for (DifferentialPair pair : pairs) {
      board.rules.differentialPairs.add(pair.withCoupledSpacing(gapBoard));
    }
    return true;
  }

  private static boolean applyDiffPairUncoupled(
      BasicBoard board, List<Net> matchedNets, ConstraintBounds bounds) {
    Double uncoupledUm = firstNonNull(bounds.maxUm(), bounds.optUm(), bounds.minimumUm());
    if (uncoupledUm == null || board.rules.differentialPairs == null) {
      return false;
    }
    double uncoupledBoard = umToBoard(board, uncoupledUm);
    Set<DifferentialPair> pairs = collectDiffPairs(board, matchedNets);
    if (pairs.isEmpty()) {
      return false;
    }
    for (DifferentialPair pair : pairs) {
      board.rules.differentialPairs.add(pair.withMaxUncoupledLength(uncoupledBoard));
    }
    return true;
  }

  private static boolean applyLength(
      BasicBoard board,
      List<Net> matchedNets,
      ConstraintBounds bounds,
      String prefix,
      List<String> warnings) {
    if (bounds.minimumUm() == null && bounds.maxUm() == null) {
      if (bounds.optUm() != null) {
        warnings.add(
            prefix
                + "length constraint has only (opt "
                + KiCadDesignRules.formatMm(bounds.optUm())
                + ") without min/max bounds and was not applied");
      }
      return false;
    }
    boolean warnedMaxLessThanMin = false;
    for (Net net : matchedNets) {
      NetLengthConstraint existing = net.getExplicitLengthConstraint();
      long existingMinNm =
          (existing != null && existing.hasMin())
              ? PhysicalLengthUnits.boardToNm(existing.minLength(), board.communication)
              : 0L;
      long existingMaxNm =
          (existing != null && existing.hasMax())
              ? PhysicalLengthUnits.boardToNm(existing.maxLength(), board.communication)
              : 0L;
      long minNm = bounds.minimumUm() != null ? umToNm(bounds.minimumUm()) : existingMinNm;
      long maxNm = bounds.maxUm() != null ? umToNm(bounds.maxUm()) : existingMaxNm;
      if (minNm > 0L && maxNm > 0L && maxNm < minNm) {
        if (!warnedMaxLessThanMin) {
          warnings.add(
              prefix
                  + "length max ("
                  + KiCadDesignRules.formatMm(maxNm / 1000.0)
                  + ") is less than min ("
                  + KiCadDesignRules.formatMm(minNm / 1000.0)
                  + "); max bound ignored");
          warnedMaxLessThanMin = true;
        }
        maxNm = 0L;
      }
      net.setLengthConstraint(
          NetLengthConstraint.fromNanometers(minNm, maxNm, board.communication));
    }
    return true;
  }

  private static boolean applySkew(
      BasicBoard board,
      KiCadDesignRules.Rule rule,
      int ruleIndex,
      List<Net> matchedNets,
      ConstraintBounds bounds,
      String prefix,
      List<String> warnings) {
    Double skewUm = firstNonNull(bounds.maxUm(), bounds.optUm(), bounds.minimumUm());
    if (skewUm == null) {
      return false;
    }
    Set<DifferentialPair> pairs = new LinkedHashSet<>();
    Set<String> nonPairNetNames = new LinkedHashSet<>();
    for (Net net : matchedNets) {
      DifferentialPair pair =
          board.rules.differentialPairs != null
              ? board.rules.differentialPairs.findForNet(net)
              : null;
      if (pair != null) {
        pairs.add(pair);
      } else if (net.name != null && !net.name.isBlank()) {
        nonPairNetNames.add(net.name);
      }
    }

    boolean applied = false;
    if (!pairs.isEmpty()) {
      double skewBoard = umToBoard(board, skewUm);
      for (DifferentialPair pair : pairs) {
        board.rules.differentialPairs.add(pair.withMaxSkew(skewBoard));
      }
      applied = true;
    }
    if (nonPairNetNames.size() >= 2 && board.rules.matchedLengthGroups != null) {
      String groupName =
          (rule.name() != null && !rule.name().isBlank())
              ? rule.name().trim()
              : "kicad_skew_" + (ruleIndex + 1);
      board.rules.matchedLengthGroups.add(
          new MatchedLengthGroup(
              groupName, List.copyOf(nonPairNetNames), umToNm(skewUm), 0.0, 0L, 0.0));
      applied = true;
    } else if (nonPairNetNames.size() == 1 && pairs.isEmpty()) {
      warnings.add(prefix + "skew constraint matched fewer than 2 non-diff-pair nets, skipped");
    }
    return applied;
  }

  private static Set<DifferentialPair> collectDiffPairs(BasicBoard board, List<Net> matchedNets) {
    Set<DifferentialPair> pairs = new LinkedHashSet<>();
    for (Net net : matchedNets) {
      DifferentialPair pair = board.rules.differentialPairs.findForNet(net);
      if (pair != null) {
        pairs.add(pair);
      }
    }
    return pairs;
  }

  private static String kicadClassName(NetClass netClass) {
    if (netClass == null || "kicad_default".equals(netClass.getName())) {
      return "Default";
    }
    return netClass.getName();
  }

  private static Double firstNonNull(Double a, Double b, Double c) {
    if (a != null) {
      return a;
    }
    return b != null ? b : c;
  }

  private static long umToNm(double um) {
    return Math.round(um * PhysicalLengthUnits.NM_PER_UM);
  }

  private static double umToBoard(BasicBoard board, double um) {
    return PhysicalLengthUnits.nmToBoard(umToNm(um), board.communication);
  }
}
