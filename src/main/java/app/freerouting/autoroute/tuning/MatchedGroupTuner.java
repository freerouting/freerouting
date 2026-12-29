package app.freerouting.autoroute.tuning;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.TrackPropagation;
import app.freerouting.rules.TuningProfile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Post-route length and phase-matching engine for multi-net {@link MatchedLengthGroup} channels.
 *
 * <p>Equalizes all routed members of each group to either an explicit target or the longest /
 * slowest routed member, supporting both physical length ({@code nm}) and time-domain ({@code ps} /
 * {@code degrees@Hz}) targets while preserving {@link DifferentialPair} intra-pair skew.
 */
public final class MatchedGroupTuner {

  private static final int MAX_ITERATIONS_PER_NET = 20;
  private static final int MAX_GROUP_PASSES = 2;

  /** Summary of tuning results for a single matched-length group. */
  public record GroupSummary(
      String groupName,
      int memberCount,
      boolean timeDomain,
      double targetValue,
      double maxSkewBefore,
      double maxSkewAfter,
      int meandersInserted) {}

  /** Aggregate summary of matched-group tuning across all groups on a board. */
  public record GroupTuningReport(
      int groupsAttempted,
      int groupsMatched,
      int totalMeandersInserted,
      double totalLengthAddedMm,
      List<GroupSummary> groups) {}

  private MatchedGroupTuner() {}

  /** Equalizes all {@link MatchedLengthGroup} definitions on {@code board}. */
  public static GroupTuningReport tune(RoutingBoard board) {
    return tune(board, () -> false);
  }

  /** Equalizes all {@link MatchedLengthGroup} definitions on {@code board} with cancellation. */
  public static GroupTuningReport tune(RoutingBoard board, BooleanSupplier stopRequested) {
    if (board == null
        || board.rules == null
        || board.rules.matchedLengthGroups == null
        || board.rules.matchedLengthGroups.isEmpty()) {
      return new GroupTuningReport(0, 0, 0, 0.0, List.of());
    }
    return tune(board, board.rules.matchedLengthGroups.all(), stopRequested);
  }

  /** Equalizes the specified {@link MatchedLengthGroup} collection on {@code board}. */
  public static GroupTuningReport tune(
      RoutingBoard board, Collection<MatchedLengthGroup> groups, BooleanSupplier stopRequested) {
    if (board == null || board.rules == null || groups == null || groups.isEmpty()) {
      return new GroupTuningReport(0, 0, 0, 0.0, List.of());
    }

    boolean fortyFiveOnly = board.rules.getTraceAngleRestriction() != AngleRestriction.NONE;
    double oneMm =
        board.communication != null ? board.communication.getResolution(Unit.MM) : 10000.0;
    long quantFloorNm = PhysicalLengthUnits.mmToNm(0.01);

    int groupsAttempted = 0;
    int groupsMatched = 0;
    int totalMeanders = 0;
    double totalAddedBoard = 0.0;
    List<GroupSummary> summaries = new ArrayList<>();

    List<MatchedLengthGroup> orderedGroups = new ArrayList<>(groups);
    orderedGroups.sort(
        java.util.Comparator.comparing(
            g -> g != null ? g.name() : "", String.CASE_INSENSITIVE_ORDER));

    for (MatchedLengthGroup group : orderedGroups) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }
      if (group == null || group.netNames().isEmpty()) {
        continue;
      }

      List<List<Net>> members = resolveRoutedMembers(board, group.netNames());
      if (members.size() < 2) {
        continue;
      }

      groupsAttempted++;
      Boolean useTimeDomainFlag = shouldUseTimeDomain(board, group, members);
      if (useTimeDomainFlag == null) {
        FRLogger.warn(
            "MatchedGroupTuner["
                + group.name()
                + "]: explicit time-domain rule cannot be evaluated because at least one member"
                + " lacks an applicable propagation delay model; skipping group.");
        continue;
      }
      boolean useTimeDomain = useTimeDomainFlag;
      double effSpacingFactor =
          Math.max(
              board.rules.getMeanderSelfSpacingFactor(),
              group.minSelfSpacingFactor() > 0.0 ? group.minSelfSpacingFactor() : 3.0);

      double skewBefore = measureGroupSkew(members, useTimeDomain);
      double targetValue = computeGroupTarget(group, members, useTimeDomain);
      int meandersForGroup = 0;
      Set<DifferentialPair> affectedPairs = new LinkedHashSet<>();

      for (int pass = 0; pass < MAX_GROUP_PASSES; pass++) {
        if (stopRequested != null && stopRequested.getAsBoolean()) {
          break;
        }
        int passMeanders = 0;

        // Collectively meander any differential pair whose both legs belong to this group so
        // intra-pair skew stays bounded while approaching the shared group target.
        for (CoupledGroupPair coupledPair : findCoupledPairsInGroup(board, members)) {
          if (stopRequested != null && stopRequested.getAsBoolean()) {
            break;
          }
          double posStart = coupledPair.posMember.get(0).getLogicalEffectiveLengthBoardUnits();
          double negStart = coupledPair.negMember.get(0).getLogicalEffectiveLengthBoardUnits();
          int inserted =
              tuneCoupledPairCollectively(
                  board,
                  group,
                  coupledPair.posMember,
                  coupledPair.negMember,
                  targetValue,
                  useTimeDomain,
                  quantFloorNm,
                  effSpacingFactor,
                  fortyFiveOnly,
                  oneMm,
                  stopRequested);
          if (inserted > 0) {
            passMeanders += inserted;
            meandersForGroup += inserted;
            totalAddedBoard +=
                Math.max(
                    0.0,
                    coupledPair.posMember.get(0).getLogicalEffectiveLengthBoardUnits() - posStart);
            totalAddedBoard +=
                Math.max(
                    0.0,
                    coupledPair.negMember.get(0).getLogicalEffectiveLengthBoardUnits() - negStart);
            if (coupledPair.pair.hasMaxSkew() || coupledPair.pair.hasMaxSkewPs()) {
              affectedPairs.add(coupledPair.pair);
            }
          }
        }

        for (List<Net> memberSubnets : members) {
          if (stopRequested != null && stopRequested.getAsBoolean()) {
            break;
          }
          Net primary = memberSubnets.get(0);
          double startBoard = primary.getLogicalEffectiveLengthBoardUnits();
          int inserted =
              tuneMember(
                  board,
                  group,
                  memberSubnets,
                  targetValue,
                  useTimeDomain,
                  quantFloorNm,
                  effSpacingFactor,
                  fortyFiveOnly,
                  oneMm,
                  stopRequested);
          if (inserted > 0) {
            passMeanders += inserted;
            meandersForGroup += inserted;
            totalAddedBoard +=
                Math.max(0.0, primary.getLogicalEffectiveLengthBoardUnits() - startBoard);
            if (board.rules.differentialPairs != null) {
              for (Net sub : memberSubnets) {
                DifferentialPair pair = board.rules.differentialPairs.findForNet(sub.netNumber);
                if (pair != null && (pair.hasMaxSkew() || pair.hasMaxSkewPs())) {
                  affectedPairs.add(pair);
                }
              }
            }
          }
        }
        if (passMeanders == 0) {
          break;
        }
        // Re-equalize any affected differential pairs so intra-pair skew stays clean.
        if (!affectedPairs.isEmpty()) {
          DifferentialPairSkewTuner.tune(board, affectedPairs, stopRequested);
        }
      }

      totalMeanders += meandersForGroup;
      double skewAfter = measureGroupSkew(members, useTimeDomain);
      boolean matched = isGroupMatched(group, members, targetValue, useTimeDomain, quantFloorNm);
      if (matched) {
        groupsMatched++;
      }

      summaries.add(
          new GroupSummary(
              group.name(),
              members.size(),
              useTimeDomain,
              targetValue,
              skewBefore,
              skewAfter,
              meandersForGroup));

      FRLogger.info(
          String.format(
              Locale.ROOT,
              "MatchedGroupTuner[%s]: %d members (%s), skew %.3f -> %.3f %s, inserted %d meander(s).",
              group.name(),
              members.size(),
              useTimeDomain ? "time-domain" : "length",
              skewBefore,
              skewAfter,
              useTimeDomain ? "ps" : "mm",
              meandersForGroup));
    }

    return new GroupTuningReport(
        groupsAttempted,
        groupsMatched,
        totalMeanders,
        PhysicalLengthUnits.boardToMm(totalAddedBoard, board.communication),
        List.copyOf(summaries));
  }

  private static int tuneMember(
      RoutingBoard board,
      MatchedLengthGroup group,
      List<Net> memberSubnets,
      double targetValue,
      boolean useTimeDomain,
      long quantFloorNm,
      double effSpacingFactor,
      boolean fortyFiveOnly,
      double oneMm,
      BooleanSupplier stopRequested) {
    Net primary = memberSubnets.get(0);
    int inserted = 0;

    Set<Integer> preExistingUnfixedIds = new HashSet<>();
    for (Net sub : memberSubnets) {
      for (Item item : board.getConnectableItems(sub.netNumber)) {
        if (item instanceof PolylineTrace trace && !trace.isShoveFixed()) {
          preExistingUnfixedIds.add(trace.getId());
        }
      }
    }

    try {
      for (int iter = 0; iter < MAX_ITERATIONS_PER_NET; iter++) {
        if (stopRequested != null && stopRequested.getAsBoolean()) {
          break;
        }

        double currentVal = measureMemberValue(primary, useTimeDomain);
        double tol =
            useTimeDomain
                ? Math.max(0.05, group.effectiveTolerancePs(targetValue))
                : (double)
                    Math.max(quantFloorNm, group.effectiveToleranceNm(Math.round(targetValue)));
        double deficit = targetValue - currentVal;
        if (deficit <= tol) {
          break;
        }

        boolean insertedInIter = false;
        for (Net sub : memberSubnets) {
          NetLengthConstraint lc = sub.getLengthConstraint();
          double maxExtra =
              (lc != null && lc.maxLength() > 0.0)
                  ? Math.max(0.0, lc.maxLength() - sub.getEffectiveLengthBoardUnits())
                  : Double.POSITIVE_INFINITY;
          if (maxExtra <= 0.0) {
            continue;
          }

          int count =
              useTimeDomain
                  ? PostRouteLengthTuner.tuneNetExtraLength(
                      board,
                      sub,
                      layer -> deficitPsToBoard(board, sub, layer, deficit),
                      maxExtra,
                      effSpacingFactor,
                      fortyFiveOnly,
                      oneMm,
                      stopRequested)
                  : PostRouteLengthTuner.tuneNetExtraLength(
                      board,
                      sub,
                      PhysicalLengthUnits.nmToBoard(Math.round(deficit), board.communication),
                      maxExtra,
                      effSpacingFactor,
                      fortyFiveOnly,
                      oneMm,
                      stopRequested);
          if (count > 0) {
            inserted += count;
            insertedInIter = true;
            break;
          }
        }

        if (!insertedInIter) {
          break;
        }
        double afterVal = measureMemberValue(primary, useTimeDomain);
        if (afterVal <= currentVal) {
          break;
        }
      }
    } finally {
      for (Net sub : memberSubnets) {
        for (Item item : board.getConnectableItems(sub.netNumber)) {
          if (item instanceof PolylineTrace trace
              && !trace.isShoveFixed()
              && !preExistingUnfixedIds.contains(trace.getId())) {
            trace.setFixedState(FixedState.SHOVE_FIXED);
          }
        }
      }
    }
    return inserted;
  }

  private record CoupledGroupPair(
      DifferentialPair pair, List<Net> posMember, List<Net> negMember) {}

  private static List<CoupledGroupPair> findCoupledPairsInGroup(
      RoutingBoard board, List<List<Net>> members) {
    if (board.rules.differentialPairs == null || board.rules.differentialPairs.isEmpty()) {
      return List.of();
    }
    List<CoupledGroupPair> result = new ArrayList<>();
    Set<String> seenPairs = new HashSet<>();
    for (int i = 0; i < members.size(); i++) {
      List<Net> mA = members.get(i);
      for (Net subA : mA) {
        DifferentialPair pair = board.rules.differentialPairs.findForNet(subA.netNumber);
        if (pair == null || pair.positiveNet() == null || pair.negativeNet() == null) {
          continue;
        }
        String key = pair.baseName() != null ? pair.baseName() : "";
        if (seenPairs.contains(key)) {
          continue;
        }
        boolean aIsPos = memberContainsNet(mA, pair.positiveNet().netNumber);
        boolean aIsNeg = memberContainsNet(mA, pair.negativeNet().netNumber);
        if (!aIsPos && !aIsNeg) {
          continue;
        }
        int partnerNetNo = aIsPos ? pair.negativeNet().netNumber : pair.positiveNet().netNumber;
        for (int j = 0; j < members.size(); j++) {
          if (i == j) {
            continue;
          }
          List<Net> mB = members.get(j);
          if (memberContainsNet(mB, partnerNetNo)) {
            seenPairs.add(key);
            result.add(
                aIsPos ? new CoupledGroupPair(pair, mA, mB) : new CoupledGroupPair(pair, mB, mA));
            break;
          }
        }
      }
    }
    result.sort(
        java.util.Comparator.comparing(
            cp -> cp.pair.baseName() != null ? cp.pair.baseName() : "", String::compareTo));
    return result;
  }

  private static boolean memberContainsNet(List<Net> member, int netNo) {
    for (Net sub : member) {
      if (sub.netNumber == netNo) {
        return true;
      }
    }
    return false;
  }

  private static int tuneCoupledPairCollectively(
      RoutingBoard board,
      MatchedLengthGroup group,
      List<Net> posMember,
      List<Net> negMember,
      double targetValue,
      boolean useTimeDomain,
      long quantFloorNm,
      double effSpacingFactor,
      boolean fortyFiveOnly,
      double oneMm,
      BooleanSupplier stopRequested) {
    Net posPrimary = posMember.get(0);
    Net negPrimary = negMember.get(0);
    int inserted = 0;
    double tol =
        useTimeDomain
            ? Math.max(0.05, group.effectiveTolerancePs(targetValue))
            : (double) Math.max(quantFloorNm, group.effectiveToleranceNm(Math.round(targetValue)));

    Set<Integer> preExistingUnfixedIds = new HashSet<>();
    for (Net sub : posMember) {
      for (Item item : board.getConnectableItems(sub.netNumber)) {
        if (item instanceof PolylineTrace trace && !trace.isShoveFixed()) {
          preExistingUnfixedIds.add(trace.getId());
        }
      }
    }
    for (Net sub : negMember) {
      for (Item item : board.getConnectableItems(sub.netNumber)) {
        if (item instanceof PolylineTrace trace && !trace.isShoveFixed()) {
          preExistingUnfixedIds.add(trace.getId());
        }
      }
    }

    try {
      for (int iter = 0; iter < MAX_ITERATIONS_PER_NET; iter++) {
        if (stopRequested != null && stopRequested.getAsBoolean()) {
          break;
        }
        double posVal = measureMemberValue(posPrimary, useTimeDomain);
        double negVal = measureMemberValue(negPrimary, useTimeDomain);
        double posDeficit = targetValue - posVal;
        double negDeficit = targetValue - negVal;
        if (posDeficit <= tol || negDeficit <= tol) {
          break;
        }

        // Advance the currently shorter leg toward the common target deficit so both legs stay
        // balanced throughout collective group tuning.
        double commonDeficit = Math.min(posDeficit, negDeficit);
        boolean posFirst = posVal <= negVal;
        List<Net> first = posFirst ? posMember : negMember;
        List<Net> second = posFirst ? negMember : posMember;
        double firstDeficit = posFirst ? posDeficit : negDeficit;
        double secondDeficit = posFirst ? negDeficit : posDeficit;

        double firstBefore = measureMemberValue(first.get(0), useTimeDomain);
        int addedFirst =
            insertSingleStepForMember(
                board,
                first,
                Math.min(firstDeficit, commonDeficit),
                useTimeDomain,
                effSpacingFactor,
                fortyFiveOnly,
                oneMm,
                stopRequested);
        if (addedFirst == 0) {
          break;
        }
        inserted += addedFirst;
        double firstAfter = measureMemberValue(first.get(0), useTimeDomain);
        double matchedStep = Math.max(0.0, firstAfter - firstBefore);
        double secondTarget =
            matchedStep > 0.0
                ? Math.min(secondDeficit, matchedStep)
                : Math.min(secondDeficit, commonDeficit);

        if (secondTarget > tol) {
          int addedSecond =
              insertSingleStepForMember(
                  board,
                  second,
                  secondTarget,
                  useTimeDomain,
                  effSpacingFactor,
                  fortyFiveOnly,
                  oneMm,
                  stopRequested);
          if (addedSecond > 0) {
            inserted += addedSecond;
          } else {
            break;
          }
        }
      }
    } finally {
      for (Net sub : posMember) {
        for (Item item : board.getConnectableItems(sub.netNumber)) {
          if (item instanceof PolylineTrace trace
              && !trace.isShoveFixed()
              && !preExistingUnfixedIds.contains(trace.getId())) {
            trace.setFixedState(FixedState.SHOVE_FIXED);
          }
        }
      }
      for (Net sub : negMember) {
        for (Item item : board.getConnectableItems(sub.netNumber)) {
          if (item instanceof PolylineTrace trace
              && !trace.isShoveFixed()
              && !preExistingUnfixedIds.contains(trace.getId())) {
            trace.setFixedState(FixedState.SHOVE_FIXED);
          }
        }
      }
    }
    return inserted;
  }

  private static int insertSingleStepForMember(
      RoutingBoard board,
      List<Net> memberSubnets,
      double deficit,
      boolean useTimeDomain,
      double effSpacingFactor,
      boolean fortyFiveOnly,
      double oneMm,
      BooleanSupplier stopRequested) {
    for (Net sub : memberSubnets) {
      NetLengthConstraint lc = sub.getLengthConstraint();
      double maxExtra =
          (lc != null && lc.maxLength() > 0.0)
              ? Math.max(0.0, lc.maxLength() - sub.getEffectiveLengthBoardUnits())
              : Double.POSITIVE_INFINITY;
      if (maxExtra <= 0.0) {
        continue;
      }

      int count =
          useTimeDomain
              ? PostRouteLengthTuner.tuneNetExtraLength(
                  board,
                  sub,
                  layer -> deficitPsToBoard(board, sub, layer, deficit),
                  maxExtra,
                  effSpacingFactor,
                  fortyFiveOnly,
                  oneMm,
                  stopRequested)
              : PostRouteLengthTuner.tuneNetExtraLength(
                  board,
                  sub,
                  PhysicalLengthUnits.nmToBoard(Math.round(deficit), board.communication),
                  maxExtra,
                  effSpacingFactor,
                  fortyFiveOnly,
                  oneMm,
                  stopRequested);
      if (count > 0) {
        return count;
      }
    }
    return 0;
  }

  static double deficitPsToBoard(RoutingBoard board, Net net, double deficitPs) {
    return deficitPsToBoard(board, net, -1, deficitPs);
  }

  static double deficitPsToBoard(
      RoutingBoard board, Net net, int preferredLayer, double deficitPs) {
    if (deficitPs <= 0.0 || board.rules == null || net.getNetClass() == null) {
      return 0.0;
    }
    TuningProfile profile = net.getNetClass().getTuningProfile(board.rules);
    if (profile == null) {
      return 0.0;
    }
    double rate = 0.0;
    if (preferredLayer >= 0
        && board.layerStructure != null
        && preferredLayer < board.layerStructure.layers.length) {
      TrackPropagation tp =
          profile.getTrackPropagation(board.layerStructure.layers[preferredLayer].name);
      if (tp != null && tp.timeLengthFactor() > 0.0) {
        rate = tp.timeLengthFactor();
      }
    }
    if (rate <= 0.0) {
      for (Item item : board.getConnectableItems(net.netNumber)) {
        if (item instanceof PolylineTrace trace && board.layerStructure != null) {
          int layer = trace.getLayer();
          if (layer >= 0 && layer < board.layerStructure.layers.length) {
            TrackPropagation tp =
                profile.getTrackPropagation(board.layerStructure.layers[layer].name);
            if (tp != null && tp.timeLengthFactor() > 0.0) {
              rate = tp.timeLengthFactor();
              break;
            }
          }
        }
      }
    }
    if (rate <= 0.0) {
      return 0.0;
    }
    long nm = PhysicalLengthUnits.psToNm(deficitPs, rate);
    return PhysicalLengthUnits.nmToBoard(nm, board.communication);
  }

  private static List<List<Net>> resolveRoutedMembers(RoutingBoard board, List<String> netNames) {
    List<List<Net>> result = new ArrayList<>();
    for (String rawName : netNames) {
      Collection<Net> subnets = board.rules.nets.get(rawName);
      if (subnets == null || subnets.isEmpty()) {
        // Case-insensitive fallback
        List<Net> ciMatches = new ArrayList<>();
        int maxNet = board.rules.nets.maxNetNumber();
        for (int i = 1; i <= maxNet; i++) {
          Net candidate = board.rules.nets.get(i);
          if (candidate != null && candidate.name.equalsIgnoreCase(rawName)) {
            ciMatches.add(candidate);
          }
        }
        subnets = ciMatches;
      }
      if (subnets.isEmpty()) {
        continue;
      }
      List<Net> list = new ArrayList<>(subnets);
      boolean allRouted = true;
      if (board.routingLedger() != null) {
        for (Net sub : list) {
          if (board.routingLedger().incompleteCount(sub.netNumber) > 0) {
            allRouted = false;
            break;
          }
        }
      }
      if (allRouted && list.get(0).getLogicalEffectiveLengthBoardUnits() > 0.0) {
        result.add(list);
      }
    }
    return result;
  }

  private static Boolean shouldUseTimeDomain(
      RoutingBoard board, MatchedLengthGroup group, List<List<Net>> members) {
    boolean explicitTime =
        group.targetDelayPs() > 0.0 || group.tolerancePs() > 0.0 || group.phaseFrequencyHz() > 0.0;
    for (List<Net> member : members) {
      if (member.get(0).getLogicalEffectiveDelayPs() == null) {
        return explicitTime ? null : Boolean.FALSE;
      }
    }
    if (explicitTime) {
      return Boolean.TRUE;
    }
    // Also honor TuningProfile.enableTimeDomainTuning() if set on members.
    for (List<Net> member : members) {
      Net primary = member.get(0);
      if (primary.getNetClass() != null) {
        TuningProfile tp = primary.getNetClass().getTuningProfile(board.rules);
        if (tp != null && tp.enableTimeDomainTuning()) {
          return Boolean.TRUE;
        }
      }
    }
    return Boolean.FALSE;
  }

  private static double measureMemberValue(Net primary, boolean useTimeDomain) {
    if (useTimeDomain) {
      Double ps = primary.getLogicalEffectiveDelayPs();
      return ps != null ? ps : 0.0;
    }
    return (double) primary.getLogicalEffectiveLengthNm();
  }

  private static double computeGroupTarget(
      MatchedLengthGroup group, List<List<Net>> members, boolean useTimeDomain) {
    double maxVal = 0.0;
    for (List<Net> member : members) {
      maxVal = Math.max(maxVal, measureMemberValue(member.get(0), useTimeDomain));
    }
    if (useTimeDomain) {
      return group.targetDelayPs() > 0.0 ? Math.max(group.targetDelayPs(), maxVal) : maxVal;
    }
    return group.targetLengthNm() > 0L ? Math.max((double) group.targetLengthNm(), maxVal) : maxVal;
  }

  private static double measureGroupSkew(List<List<Net>> members, boolean useTimeDomain) {
    double minVal = Double.MAX_VALUE;
    double maxVal = 0.0;
    for (List<Net> member : members) {
      double val = measureMemberValue(member.get(0), useTimeDomain);
      minVal = Math.min(minVal, val);
      maxVal = Math.max(maxVal, val);
    }
    double delta = Math.max(0.0, maxVal - minVal);
    return useTimeDomain ? delta : PhysicalLengthUnits.nmToMm(Math.round(delta));
  }

  private static boolean isGroupMatched(
      MatchedLengthGroup group,
      List<List<Net>> members,
      double targetValue,
      boolean useTimeDomain,
      long quantFloorNm) {
    double tol =
        useTimeDomain
            ? Math.max(0.05, group.effectiveTolerancePs(targetValue))
            : (double) Math.max(quantFloorNm, group.effectiveToleranceNm(Math.round(targetValue)));
    for (List<Net> member : members) {
      double val = measureMemberValue(member.get(0), useTimeDomain);
      if (Math.abs(targetValue - val) > tol) {
        return false;
      }
    }
    return true;
  }
}
