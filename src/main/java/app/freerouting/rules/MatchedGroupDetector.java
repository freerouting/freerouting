package app.freerouting.rules;

import app.freerouting.board.model.items.Pin;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateless, read-only detector that proposes candidate {@link MatchedLengthGroup} bus families
 * from net names and differential-pair base names without modifying board rules.
 *
 * <p>Users opt in to accept or dismiss each proposal from the UI.
 */
public final class MatchedGroupDetector {

  private static final long DEFAULT_BUS_TOLERANCE_NM = PhysicalLengthUnits.mmToNm(0.5);
  private static final long DEFAULT_PAIR_BUS_TOLERANCE_NM = PhysicalLengthUnits.mmToNm(0.25);

  /** Matches trailing numeric indices such as {@code DDR_D0}, {@code DQ[3]}, or {@code A_12}. */
  private static final Pattern BUS_SUFFIX_PATTERN = Pattern.compile("^(.*?)([_.\\[])?(\\d+)(])?$");

  private MatchedGroupDetector() {}

  /**
   * Read-only proposal for a matched-length group.
   *
   * @param name suggested group name (e.g. {@code DDR_D*} or {@code LANE*})
   * @param netNames sorted unique logical member net names
   * @param patternHint wildcard pattern matching the proposed members
   * @param defaultToleranceNm conservative default skew tolerance in nanometers
   * @param fromDiffPairs {@code true} when derived from numbered differential pairs
   */
  public record SuggestedGroup(
      String name,
      List<String> netNames,
      String patternHint,
      long defaultToleranceNm,
      boolean fromDiffPairs) {}

  /**
   * Scans {@code boardRules} and returns candidate matched-length groups that are not already
   * registered or excluded.
   */
  public static List<SuggestedGroup> detectCandidates(BoardRules boardRules) {
    return detectCandidates(boardRules, Set.of());
  }

  /**
   * Scans {@code boardRules} and returns candidate matched-length groups, skipping any group whose
   * name (case-insensitive) appears in {@code excludedNames} or already exists in {@link
   * BoardRules#matchedLengthGroups}.
   */
  public static List<SuggestedGroup> detectCandidates(
      BoardRules boardRules, Collection<String> excludedNames) {
    if (boardRules == null || boardRules.nets == null) {
      return List.of();
    }

    Set<String> excluded = new HashSet<>();
    if (excludedNames != null) {
      for (String name : excludedNames) {
        if (name != null && !name.isBlank()) {
          excluded.add(name.trim().toLowerCase(Locale.ROOT));
        }
      }
    }
    if (boardRules.matchedLengthGroups != null) {
      for (MatchedLengthGroup existing : boardRules.matchedLengthGroups.all()) {
        if (existing != null && existing.name() != null) {
          excluded.add(existing.name().trim().toLowerCase(Locale.ROOT));
        }
      }
    }

    boolean boardHasPins = false;
    Map<String, List<Net>> netsByLogicalName = new LinkedHashMap<>();
    int maxNet = boardRules.nets.maxNetNumber();
    for (int i = 1; i <= maxNet; i++) {
      Net net = boardRules.nets.get(i);
      if (net == null || !Nets.isNormalNetNumber(net.netNumber) || net.name == null) {
        continue;
      }
      if (!boardHasPins && !net.getPins().isEmpty()) {
        boardHasPins = true;
      }
      netsByLogicalName.computeIfAbsent(net.name, _ -> new ArrayList<>()).add(net);
    }

    Set<String> pairMemberNames = new HashSet<>();
    List<SuggestedGroup> proposals = new ArrayList<>();

    // 1. Group numbered differential pairs (e.g. LANE0, LANE1, LANE2, LANE3).
    if (boardRules.differentialPairs != null && !boardRules.differentialPairs.isEmpty()) {
      Map<String, List<DifferentialPair>> pairFamilies = new LinkedHashMap<>();
      for (DifferentialPair pair : boardRules.differentialPairs.all()) {
        if (pair == null
            || pair.positiveNet() == null
            || pair.negativeNet() == null
            || pair.positiveNet().name == null
            || pair.negativeNet().name == null) {
          continue;
        }
        pairMemberNames.add(pair.positiveNet().name.toLowerCase(Locale.ROOT));
        pairMemberNames.add(pair.negativeNet().name.toLowerCase(Locale.ROOT));
        String prefix = extractBusPrefix(pair.baseName());
        if (prefix != null) {
          pairFamilies.computeIfAbsent(prefix, _ -> new ArrayList<>()).add(pair);
        }
      }
      for (Map.Entry<String, List<DifferentialPair>> entry : pairFamilies.entrySet()) {
        if (entry.getValue().size() < 2) {
          continue;
        }
        String groupName = cleanGroupName(entry.getKey());
        if (excluded.contains(groupName.toLowerCase(Locale.ROOT))) {
          continue;
        }
        Set<String> members = new LinkedHashSet<>();
        for (DifferentialPair pair : entry.getValue()) {
          members.add(pair.positiveNet().name);
          members.add(pair.negativeNet().name);
        }
        List<String> sortedMembers = new ArrayList<>(members);
        sortedMembers.sort(String.CASE_INSENSITIVE_ORDER);
        proposals.add(
            new SuggestedGroup(
                groupName,
                List.copyOf(sortedMembers),
                entry.getKey() + "*",
                DEFAULT_PAIR_BUS_TOLERANCE_NM,
                true));
      }
    }

    // 2. Group single-ended numbered buses (excluding power/ground and diff-pair legs).
    Map<String, List<String>> busFamilies = new HashMap<>();
    for (Map.Entry<String, List<Net>> entry : netsByLogicalName.entrySet()) {
      String logicalName = entry.getKey();
      if (pairMemberNames.contains(logicalName.toLowerCase(Locale.ROOT))
          || PowerGroundNets.isSupplyOrGroundNet(logicalName)) {
        continue;
      }
      if (boardHasPins && totalPinCount(entry.getValue()) < 2) {
        continue;
      }
      String prefix = extractBusPrefix(logicalName);
      if (prefix != null) {
        busFamilies.computeIfAbsent(prefix, _ -> new ArrayList<>()).add(logicalName);
      }
    }

    for (Map.Entry<String, List<String>> entry : busFamilies.entrySet()) {
      List<String> members = entry.getValue();
      if (members.size() < 2) {
        continue;
      }
      String groupName = cleanGroupName(entry.getKey());
      if (excluded.contains(groupName.toLowerCase(Locale.ROOT))) {
        continue;
      }
      if (boardHasPins && !sharesCommonComponent(members, netsByLogicalName)) {
        continue;
      }
      members.sort(String.CASE_INSENSITIVE_ORDER);
      proposals.add(
          new SuggestedGroup(
              groupName,
              List.copyOf(members),
              entry.getKey() + "*",
              DEFAULT_BUS_TOLERANCE_NM,
              false));
    }

    proposals.sort(
        Comparator.comparing(SuggestedGroup::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(SuggestedGroup::name));
    return List.copyOf(proposals);
  }

  private static String extractBusPrefix(String rawName) {
    if (rawName == null) {
      return null;
    }
    String trimmed = rawName.trim();
    if (trimmed.length() < 2) {
      return null;
    }
    Matcher matcher = BUS_SUFFIX_PATTERN.matcher(trimmed);
    if (!matcher.matches()) {
      return null;
    }
    String prefix = matcher.group(1);
    String openDelim = matcher.group(2);
    String closeDelim = matcher.group(4);
    if ("[".equals(openDelim) != "]".equals(closeDelim)) {
      return null;
    }
    if (prefix == null || prefix.isBlank()) {
      return null;
    }
    // Require a meaningful non-digit prefix after the last hierarchical slash.
    int localStart = prefix.lastIndexOf('/') + 1;
    String localPrefix = prefix.substring(localStart);
    if (localPrefix.length() < 2 && openDelim == null) {
      return null;
    }
    boolean hasLetter = false;
    for (int i = 0; i < localPrefix.length(); i++) {
      if (Character.isLetter(localPrefix.charAt(i))) {
        hasLetter = true;
        break;
      }
    }
    if (!hasLetter) {
      return null;
    }
    return prefix + (openDelim != null ? openDelim : "");
  }

  private static String cleanGroupName(String prefix) {
    String cleaned = prefix;
    while (!cleaned.isEmpty()) {
      char last = cleaned.charAt(cleaned.length() - 1);
      if (last == '_' || last == '.' || last == '[') {
        cleaned = cleaned.substring(0, cleaned.length() - 1);
      } else {
        break;
      }
    }
    return cleaned.isEmpty() ? prefix : cleaned;
  }

  private static int totalPinCount(List<Net> subnets) {
    int count = 0;
    for (Net net : subnets) {
      count += net.getPins().size();
    }
    return count;
  }

  private static boolean sharesCommonComponent(
      List<String> memberNames, Map<String, List<Net>> netsByLogicalName) {
    Map<Integer, Integer> componentVotes = new HashMap<>();
    for (String name : memberNames) {
      Set<Integer> seenForNet = new HashSet<>();
      List<Net> subnets = netsByLogicalName.getOrDefault(name, List.of());
      for (Net net : subnets) {
        for (Pin pin : net.getPins()) {
          int compId = pin.getComponentId();
          if (compId > 0 && seenForNet.add(compId)) {
            int votes = componentVotes.merge(compId, 1, Integer::sum);
            if (votes >= 2) {
              return true;
            }
          }
        }
      }
    }
    return false;
  }
}
