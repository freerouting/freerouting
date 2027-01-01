package app.freerouting.gui.windows.routing;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.state.Communication;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.DifferentialPairDetector;
import app.freerouting.rules.ImpedanceSolver;
import app.freerouting.rules.MatchedGroupDetector;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.MatchedLengthGroups;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.Nets;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.StackupProfile;
import app.freerouting.rules.TuningRuleAdvisor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Headless-testable controller mediating between {@link WindowLengthTuning} and {@link BoardRules}
 * / {@link TuningRuleAdvisor} without creating top-level Swing windows.
 */
public final class LengthTuningUiController {

  /** Common differential-pair presets designed for beginner-friendly 1-click setup. */
  public record DiffPairPreset(String id, String label, Double targetZdiffOhms, double maxSkewMm) {
    @Override
    public String toString() {
      return label;
    }
  }

  /** Standard industry presets shown in the differential-pair preset menu. */
  public static final List<DiffPairPreset> DIFF_PAIR_PRESETS =
      List.of(
          new DiffPairPreset("usb2", "USB 2.0 (90 Ω, 0.25 mm skew)", 90.0, 0.25),
          new DiffPairPreset("eth100", "Ethernet / PCIe (100 Ω, 0.25 mm skew)", 100.0, 0.25),
          new DiffPairPreset("lvds100", "LVDS / HDMI (100 Ω, 0.15 mm skew)", 100.0, 0.15),
          new DiffPairPreset("can120", "CAN / RS-485 (120 Ω, 1.00 mm skew)", 120.0, 1.00));

  /** Explicit match mode for multi-net groups (length OR delay, mirroring KiCad). */
  public enum GroupMatchMode {
    LENGTH_LONGEST("Length (longest)"),
    LENGTH_TARGET("Length (target)"),
    DELAY_PS("Delay (ps)");

    private final String label;

    GroupMatchMode(String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  /** Display row for the Differential Pairs tab. */
  public record PairRow(
      DifferentialPair pair,
      String baseName,
      String posNetName,
      String negNetName,
      Double targetZdiffOhms,
      double estimatedZdiffOhms,
      double widthUser,
      double gapUser,
      double maxSkewUser,
      boolean coupled,
      String status,
      String detail) {}

  /** Candidate item displayed inside the {@code Scan Board...} checklist dialog. */
  public record PairScanCandidate(
      DifferentialPair pair, boolean alreadyRegistered, double suggestedGapUser, String summary) {}

  /** Display row for the Matched Groups tab. */
  public record GroupRow(
      MatchedLengthGroup group,
      String name,
      List<String> memberNames,
      String memberSummary,
      GroupMatchMode mode,
      String modeLabel,
      double toleranceUser,
      double tolerancePs,
      double targetUser,
      double targetDelayPs,
      String status) {}

  /** Display row for the Single Nets tab (explicitly constrained single nets only). */
  public record SingleNetRow(
      Net net,
      String netName,
      String netClassName,
      double currentUser,
      double minUser,
      double maxUser,
      double flightUser,
      boolean explicitConstraint,
      boolean hasExplicitMeander,
      String status,
      String detail) {}

  /** Search hit used by the net picker without dumping the entire netlist into a main table. */
  public record NetSearchHit(
      String netName, String netClassName, double routedUser, double flightUser, boolean isPair) {}

  /** Sorted, capped net-search result exposing total matches so the UI can indicate truncation. */
  public record SearchResult(List<NetSearchHit> hits, int totalMatches) {}

  /** Result of compiling a glob or {@code /regex/} pattern with explicit syntax feedback. */
  public record PatternCompileResult(Pattern pattern, String error) {
    public boolean isValid() {
      return pattern != null && error == null;
    }
  }

  /** Stackup dropdown option mapped to {@code RouterSettings.stackupProfile}. */
  public record StackupOption(String key, String label) {
    @Override
    public String toString() {
      return label;
    }
  }

  public static final List<StackupOption> STACKUP_OPTIONS =
      List.of(
          new StackupOption("auto", "Auto (infer from board)"),
          new StackupOption("2layer", "2-Layer FR-4 (H=1.55 mm)"),
          new StackupOption("4layer", "4-Layer FR-4 (H=0.20 mm)"),
          new StackupOption("6layer", "6-Layer High-Speed (H=0.12 mm)"));

  private RoutingBoard board;
  private CoordinateTransform transform;
  private final Map<String, Double> sessionTargetZdiff = new HashMap<>();
  private final Map<String, String> originalPairClasses = new HashMap<>();
  private final Set<String> dismissedGroupSuggestions = new HashSet<>();

  /** Creates a controller bound to the given routing board and coordinate transform. */
  public LengthTuningUiController(RoutingBoard board, CoordinateTransform transform) {
    this.board = board;
    this.transform = transform;
  }

  /**
   * Updates the active board and transform without dropping session state when the board instance
   * is unchanged (e.g. during unit switches or table refreshes).
   */
  public void updateBoard(RoutingBoard newBoard, CoordinateTransform newTransform) {
    if (this.board != newBoard) {
      this.sessionTargetZdiff.clear();
      this.originalPairClasses.clear();
      this.dismissedGroupSuggestions.clear();
    }
    this.board = newBoard;
    this.transform = newTransform;
  }

  public BoardRules rules() {
    return board != null ? board.rules : null;
  }

  public Communication communication() {
    return board != null ? board.communication : null;
  }

  public CoordinateTransform transform() {
    return transform;
  }

  public String userUnitLabel() {
    return LengthUiUnits.userUnitLabel(transform);
  }

  /** Resolves the configured stackup preset key to a {@link StackupProfile}. */
  public StackupProfile resolveStackup(String key) {
    if (key != null) {
      String norm = key.trim().toLowerCase(Locale.ROOT);
      if (norm.equals("2layer") || norm.equals("2-layer")) {
        return StackupProfile.TWO_LAYER_FR4;
      }
      if (norm.equals("4layer") || norm.equals("4-layer")) {
        return StackupProfile.FOUR_LAYER_FR4;
      }
      if (norm.equals("6layer") || norm.equals("6-layer")) {
        return StackupProfile.SIX_LAYER_HIGH_SPEED;
      }
    }
    return StackupProfile.inferDefault(rules() != null ? rules().getLayerStructure() : null);
  }

  /** Returns the first signal layer index for microstrip/clearance evaluation. */
  public int defaultSignalLayer() {
    if (rules() == null
        || rules().getLayerStructure() == null
        || rules().getLayerStructure().layers == null) {
      return 0;
    }
    var layers = rules().getLayerStructure().layers;
    for (int i = 0; i < layers.length; i++) {
      if (layers[i] != null && layers[i].isSignal) {
        return i;
      }
    }
    return 0;
  }

  /** Returns summary counts and warnings covering both explicit and class-inherited rules. */
  public TuningRuleAdvisor.DetailedBoardSummary getSummary() {
    return TuningRuleAdvisor.summarizeEffective(rules(), communication());
  }

  /** Returns {@code true} if any differential pair or bus suggestion is currently excluded. */
  public boolean hasAnyExclusions() {
    BoardRules r = rules();
    boolean pairExcl =
        r != null
            && r.differentialPairs != null
            && !r.differentialPairs.getExcludedBaseNames().isEmpty();
    return pairExcl || !dismissedGroupSuggestions.isEmpty();
  }

  /** Builds rows for the Differential Pairs tab sorted deterministically by base name. */
  public List<PairRow> buildPairRows(String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || r.differentialPairs.isEmpty()) {
      return List.of();
    }
    StackupProfile stackup = resolveStackup(stackupKey);
    int layer = defaultSignalLayer();
    List<DifferentialPair> pairs = new ArrayList<>(r.differentialPairs.all());
    pairs.sort(Comparator.comparing(DifferentialPair::baseName, String.CASE_INSENSITIVE_ORDER));

    List<PairRow> rows = new ArrayList<>(pairs.size());
    for (DifferentialPair pair : pairs) {
      if (pair == null || pair.positiveNet() == null || pair.negativeNet() == null) {
        continue;
      }
      Double targetZ = sessionTargetZdiff.get(pair.baseName().toLowerCase(Locale.ROOT));
      TuningRuleAdvisor.PairAdvice advice =
          TuningRuleAdvisor.evaluatePair(r, communication(), pair, stackup, targetZ, layer);
      int posHw =
          pair.positiveNet().getNetClass() != null
              ? r.getTraceHalfWidth(pair.positiveNet().netNumber, layer)
              : Math.max(1, r.getMinTraceHalfWidth());
      int negHw =
          pair.negativeNet().getNetClass() != null
              ? r.getTraceHalfWidth(pair.negativeNet().netNumber, layer)
              : posHw;
      int effectiveHw = Math.max(posHw, negHw);
      double actualWidthUm =
          PhysicalLengthUnits.boardToMm(effectiveHw * 2.0, communication()) * 1000.0;
      double actualGapUm =
          pair.hasCoupledSpacing()
              ? PhysicalLengthUnits.boardToMm(pair.coupledSpacing(), communication()) * 1000.0
              : advice.gapUm();
      double estZdiff =
          ImpedanceSolver.computeDiffImpedanceOhms(
              Math.max(25.0, actualWidthUm), Math.max(10.0, actualGapUm), stackup);
      String status;
      if (posHw != negHw) {
        status = "Width mismatch";
      } else if (!pair.hasCoupledSpacing()) {
        status = "Gap unset (not coupled)";
      } else if (advice.status() == TuningRuleAdvisor.FeasibilityStatus.CLAMPED_TO_DRC) {
        status = "Clamped to DRC";
      } else {
        status = "Coupled";
      }
      double widthUser = LengthUiUnits.boardToUser(effectiveHw * 2.0, transform);
      double gapUser =
          pair.hasCoupledSpacing()
              ? LengthUiUnits.boardToUser(pair.coupledSpacing(), transform)
              : 0.0;
      double skewUser =
          pair.hasMaxSkew() ? LengthUiUnits.boardToUser(pair.maxSkew(), transform) : 0.0;
      String detail = advice.detail();
      String pairGroup = findGroupMembershipLabel(pair.positiveNet().name);
      if (pairGroup.isEmpty()) {
        pairGroup = findGroupMembershipLabel(pair.negativeNet().name);
      }
      if (!pairGroup.isEmpty()) {
        detail = detail + " [In group: " + pairGroup + "]";
      }
      rows.add(
          new PairRow(
              pair,
              pair.baseName(),
              pair.positiveNet().name,
              pair.negativeNet().name,
              targetZ,
              estZdiff,
              widthUser,
              gapUser,
              skewUser,
              pair.hasCoupledSpacing(),
              status,
              detail));
    }
    return rows;
  }

  /**
   * Scans the board read-only for newly detected differential pairs and existing pairs with no
   * coupled gap set yet, so the user can approve/uncheck them in a single checklist modal.
   */
  public List<PairScanCandidate> scanPairCandidates(String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null) {
      return List.of();
    }
    StackupProfile stackup = resolveStackup(stackupKey);
    int layer = defaultSignalLayer();
    List<PairScanCandidate> out = new ArrayList<>();
    for (DifferentialPair pair : DifferentialPairDetector.detect(r)) {
      TuningRuleAdvisor.PairAdvice advice =
          TuningRuleAdvisor.evaluatePair(r, communication(), pair, stackup, null, layer);
      double gapUser = LengthUiUnits.umToUser(advice.gapUm(), communication(), transform);
      out.add(
          new PairScanCandidate(
              pair,
              false,
              gapUser,
              pair.baseName()
                  + "  ("
                  + pair.positiveNet().name
                  + " / "
                  + pair.negativeNet().name
                  + ") — new, suggested gap "
                  + LengthUiUnits.formatLength(gapUser)
                  + " "
                  + userUnitLabel()));
    }
    for (DifferentialPair pair : r.differentialPairs.all()) {
      if (pair != null && !pair.hasCoupledSpacing()) {
        TuningRuleAdvisor.PairAdvice advice =
            TuningRuleAdvisor.evaluatePair(r, communication(), pair, stackup, null, layer);
        double gapUser = LengthUiUnits.umToUser(advice.gapUm(), communication(), transform);
        out.add(
            new PairScanCandidate(
                pair,
                true,
                gapUser,
                pair.baseName()
                    + "  ("
                    + pair.positiveNet().name
                    + " / "
                    + pair.negativeNet().name
                    + ") — gap unset, suggested "
                    + LengthUiUnits.formatLength(gapUser)
                    + " "
                    + userUnitLabel()));
      }
    }
    out.sort(Comparator.comparing(c -> c.pair().baseName(), String.CASE_INSENSITIVE_ORDER));
    return out;
  }

  /** Applies DRC-clamped suggested coupled spacing to the accepted scan candidates. */
  public void applyAcceptedScanCandidates(
      Collection<PairScanCandidate> accepted, String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || accepted == null) {
      return;
    }
    StackupProfile stackup = resolveStackup(stackupKey);
    int layer = defaultSignalLayer();
    for (PairScanCandidate candidate : accepted) {
      DifferentialPair pair = candidate.pair();
      TuningRuleAdvisor.PairAdvice advice =
          TuningRuleAdvisor.evaluatePair(r, communication(), pair, stackup, null, layer);
      TuningRuleAdvisor.applyPairOverride(
          r, communication(), pair, stackup, null, advice.gapUm(), advice.maxSkewUm(), layer);
    }
  }

  /**
   * Scans for missing differential pairs respecting exclusions and applies DRC-clamped coupled
   * defaults. Returns the newly registered pairs.
   */
  public List<DifferentialPair> autoDetectMissingPairs(String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null) {
      return List.of();
    }
    return TuningRuleAdvisor.detectAndApplyMissingPairs(
        r, communication(), resolveStackup(stackupKey));
  }

  /** Applies an impedance preset (or suggested DRC-clamped gap) to the specified pair. */
  public void applyPairPreset(DifferentialPair pair, DiffPairPreset preset, String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || pair == null || preset == null) {
      return;
    }
    rememberOriginalClass(pair);
    StackupProfile stackup = resolveStackup(stackupKey);
    int layer = defaultSignalLayer();
    double maxSkewUm = preset.maxSkewMm() * 1000.0;
    TuningRuleAdvisor.PairAdvice advice =
        TuningRuleAdvisor.evaluatePair(
            r, communication(), pair, stackup, preset.targetZdiffOhms(), layer);
    TuningRuleAdvisor.applyPairOverride(
        r,
        communication(),
        pair,
        stackup,
        preset.targetZdiffOhms(),
        advice.gapUm(),
        maxSkewUm,
        layer);
    if (preset.targetZdiffOhms() != null && preset.targetZdiffOhms() > 0.0) {
      sessionTargetZdiff.put(pair.baseName().toLowerCase(Locale.ROOT), preset.targetZdiffOhms());
    }
  }

  /**
   * Applies only a target impedance (solving W + Gap) or clears it when {@code null}/<=0. Preserves
   * the pair's existing {@code maxSkew} without inventing a default skew limit.
   */
  public void applyPairTargetZdiff(
      DifferentialPair pair, Double targetZdiffOhms, String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || pair == null) {
      return;
    }
    if (targetZdiffOhms == null || targetZdiffOhms <= 0.0) {
      clearPairImpedanceOverride(pair);
      return;
    }
    rememberOriginalClass(pair);
    StackupProfile stackup = resolveStackup(stackupKey);
    int layer = defaultSignalLayer();
    double existingSkewUm =
        pair.hasMaxSkew()
            ? PhysicalLengthUnits.boardToMm(pair.maxSkew(), communication()) * 1000.0
            : 0.0;
    TuningRuleAdvisor.PairAdvice advice =
        TuningRuleAdvisor.evaluatePair(r, communication(), pair, stackup, targetZdiffOhms, layer);
    TuningRuleAdvisor.applyPairOverride(
        r, communication(), pair, stackup, targetZdiffOhms, advice.gapUm(), existingSkewUm, layer);
    sessionTargetZdiff.put(pair.baseName().toLowerCase(Locale.ROOT), targetZdiffOhms);
  }

  /** Applies an explicit manual trace width on a dedicated pair class, clearing target Zdiff. */
  public void applyPairWidth(DifferentialPair pair, double widthUser) {
    BoardRules r = rules();
    if (r == null || pair == null || widthUser <= 0.0) {
      return;
    }
    rememberOriginalClass(pair);
    double widthUm = LengthUiUnits.userToUm(widthUser, communication(), transform);
    TuningRuleAdvisor.setPairTraceWidthUm(r, communication(), pair, widthUm, defaultSignalLayer());
    sessionTargetZdiff.remove(pair.baseName().toLowerCase(Locale.ROOT));
  }

  /**
   * Applies an explicit coupled gap to a differential pair (clamped to board DRC). Passing {@code
   * gapUser <= 0} explicitly uncouples the pair ({@code coupledSpacing = 0}).
   */
  public void applyPairGap(DifferentialPair pair, double gapUser, String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || pair == null) {
      return;
    }
    if (gapUser <= 0.0) {
      r.differentialPairs.add(pair.withCoupledSpacing(0.0));
      sessionTargetZdiff.remove(pair.baseName().toLowerCase(Locale.ROOT));
      return;
    }
    double gapUm = LengthUiUnits.userToUm(gapUser, communication(), transform);
    double skewUm =
        pair.hasMaxSkew()
            ? PhysicalLengthUnits.boardToMm(pair.maxSkew(), communication()) * 1000.0
            : 0.0;
    TuningRuleAdvisor.applyPairOverride(
        r,
        communication(),
        pair,
        resolveStackup(stackupKey),
        null,
        gapUm,
        skewUm,
        defaultSignalLayer());
    sessionTargetZdiff.remove(pair.baseName().toLowerCase(Locale.ROOT));
  }

  /** Applies an explicit physical max skew to a differential pair. */
  public void applyPairMaxSkew(DifferentialPair pair, double maxSkewUser) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || pair == null) {
      return;
    }
    double skewBoard = maxSkewUser > 0.0 ? LengthUiUnits.userToBoard(maxSkewUser, transform) : 0.0;
    r.differentialPairs.add(pair.withMaxSkew(skewBoard));
  }

  /** Switches a matched group cleanly between physical length and delay ({@code ps}) mode. */
  public void setGroupMatchMode(MatchedLengthGroup group, GroupMatchMode mode) {
    BoardRules r = rules();
    if (r == null || group == null || mode == null) {
      return;
    }
    if (r.matchedLengthGroups == null) {
      r.matchedLengthGroups = new MatchedLengthGroups();
    }
    MatchedLengthGroup updated =
        switch (mode) {
          case LENGTH_LONGEST ->
              new MatchedLengthGroup(
                  group.name(),
                  group.netNames(),
                  group.toleranceNm() > 0L ? group.toleranceNm() : PhysicalLengthUnits.mmToNm(0.5),
                  group.ratioTolerance(),
                  0L,
                  group.minSelfSpacingFactor(),
                  0.0,
                  0.0,
                  0.0);
          case LENGTH_TARGET ->
              new MatchedLengthGroup(
                  group.name(),
                  group.netNames(),
                  group.toleranceNm() > 0L ? group.toleranceNm() : PhysicalLengthUnits.mmToNm(0.5),
                  group.ratioTolerance(),
                  group.targetLengthNm() > 0L
                      ? group.targetLengthNm()
                      : PhysicalLengthUnits.mmToNm(10.0),
                  group.minSelfSpacingFactor(),
                  0.0,
                  0.0,
                  0.0);
          case DELAY_PS ->
              new MatchedLengthGroup(
                  group.name(),
                  group.netNames(),
                  group.toleranceNm(),
                  group.ratioTolerance(),
                  0L,
                  group.minSelfSpacingFactor(),
                  group.targetDelayPs(),
                  group.tolerancePs() > 0.0 ? group.tolerancePs() : 5.0,
                  group.phaseFrequencyHz());
        };
    r.matchedLengthGroups.add(updated);
  }

  /**
   * Detaches any synthetic {@code fr_diff_<baseName>} class created for impedance solving and
   * restores the pair's original net class when known (keeping coupled gap and skew intact).
   */
  public boolean clearPairImpedanceOverride(DifferentialPair pair) {
    if (pair == null) {
      return false;
    }
    String key = pair.baseName().toLowerCase(Locale.ROOT);
    sessionTargetZdiff.remove(key);
    String origClassName = originalPairClasses.remove(key);
    boolean detached = TuningRuleAdvisor.clearDedicatedPairNetClass(rules(), pair);
    if (detached && origClassName != null && rules() != null && rules().netClasses != null) {
      NetClass origClass = rules().netClasses.get(origClassName);
      if (origClass != null) {
        for (Net sub : logicalSubnets(pair.positiveNet().name)) {
          sub.setClass(origClass);
        }
        for (Net sub : logicalSubnets(pair.negativeNet().name)) {
          sub.setClass(origClass);
        }
      }
    }
    return detached;
  }

  /** Updates advanced differential-pair limits (`maxUncoupledLength`, `maxSkewPs`). */
  public void setPairAdvanced(DifferentialPair pair, double maxUncoupledUser, double maxSkewPs) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || pair == null) {
      return;
    }
    double uncoupledBoard =
        maxUncoupledUser > 0.0 ? LengthUiUnits.userToBoard(maxUncoupledUser, transform) : 0.0;
    double skewPs = Double.isFinite(maxSkewPs) && maxSkewPs > 0.0 ? maxSkewPs : 0.0;
    r.differentialPairs.add(pair.withMaxUncoupledLength(uncoupledBoard).withMaxSkewPs(skewPs));
  }

  /** Manually registers a differential pair from two logical net names. */
  public DifferentialPair addManualPair(
      String baseName, String posNetName, String negNetName, String stackupKey) {
    BoardRules r = rules();
    if (r == null || r.differentialPairs == null || r.nets == null) {
      throw new IllegalStateException("Board rules are not available.");
    }
    Net pos = findPrimaryNet(posNetName);
    Net neg = findPrimaryNet(negNetName);
    if (pos == null || neg == null) {
      throw new IllegalArgumentException("Both positive and negative nets must exist.");
    }
    if (pos.name.equalsIgnoreCase(neg.name)) {
      throw new IllegalArgumentException("Positive and negative nets must be different.");
    }
    String effectiveName =
        (baseName != null && !baseName.isBlank()) ? baseName.trim() : pos.name + "_" + neg.name;
    DifferentialPair pair = new DifferentialPair(pos, neg, effectiveName);
    TuningRuleAdvisor.PairAdvice advice =
        TuningRuleAdvisor.evaluatePair(
            r, communication(), pair, resolveStackup(stackupKey), null, defaultSignalLayer());
    TuningRuleAdvisor.applyPairOverride(
        r,
        communication(),
        pair,
        resolveStackup(stackupKey),
        null,
        advice.gapUm(),
        advice.maxSkewUm(),
        defaultSignalLayer());
    return r.differentialPairs.get(effectiveName);
  }

  /** Permanently excludes a differential pair (even if not yet registered). */
  public boolean excludePair(DifferentialPair pair) {
    if (pair == null) {
      return false;
    }
    String key = pair.baseName().toLowerCase(Locale.ROOT);
    sessionTargetZdiff.remove(key);
    originalPairClasses.remove(key);
    return TuningRuleAdvisor.excludePair(rules(), pair);
  }

  /** Clears differential-pair and bus-suggestion exclusions so auto-detect scans everything. */
  public void clearExclusions() {
    BoardRules r = rules();
    if (r != null && r.differentialPairs != null) {
      r.differentialPairs.clearExcluded();
    }
    dismissedGroupSuggestions.clear();
  }

  /** Builds rows for the Matched Groups tab. */
  public List<GroupRow> buildGroupRows() {
    BoardRules r = rules();
    if (r == null || r.matchedLengthGroups == null || r.matchedLengthGroups.isEmpty()) {
      return List.of();
    }
    List<MatchedLengthGroup> groups = new ArrayList<>(r.matchedLengthGroups.all());
    groups.sort(Comparator.comparing(MatchedLengthGroup::name, String.CASE_INSENSITIVE_ORDER));
    List<GroupRow> rows = new ArrayList<>(groups.size());
    for (MatchedLengthGroup g : groups) {
      if (g == null) {
        continue;
      }
      boolean timeDomain =
          g.targetDelayPs() > 0.0 || g.tolerancePs() > 0.0 || g.phaseFrequencyHz() > 0.0;
      GroupMatchMode mode;
      if (timeDomain) {
        mode = GroupMatchMode.DELAY_PS;
      } else if (g.targetLengthNm() > 0L) {
        mode = GroupMatchMode.LENGTH_TARGET;
      } else {
        mode = GroupMatchMode.LENGTH_LONGEST;
      }
      String summary = summarizeMembers(g.netNames());
      String status = g.netNames().size() < 2 ? "Needs >= 2 nets" : "Active";
      rows.add(
          new GroupRow(
              g,
              g.name(),
              g.netNames(),
              summary,
              mode,
              mode.toString(),
              LengthUiUnits.nmToUser(g.toleranceNm(), communication(), transform),
              g.tolerancePs(),
              LengthUiUnits.nmToUser(g.targetLengthNm(), communication(), transform),
              g.targetDelayPs(),
              status));
    }
    return rows;
  }

  /** Returns opt-in read-only bus-family suggestions from {@link MatchedGroupDetector}. */
  public List<MatchedGroupDetector.SuggestedGroup> suggestBusGroups() {
    return MatchedGroupDetector.detectCandidates(rules(), dismissedGroupSuggestions);
  }

  public void dismissSuggestedGroup(String groupName) {
    if (groupName != null && !groupName.isBlank()) {
      dismissedGroupSuggestions.add(groupName.trim().toLowerCase(Locale.ROOT));
    }
  }

  /** Registers an accepted bus suggestion as a {@link MatchedLengthGroup}. */
  public void acceptSuggestedGroup(MatchedGroupDetector.SuggestedGroup suggestion) {
    BoardRules r = rules();
    if (r == null || suggestion == null) {
      return;
    }
    if (r.matchedLengthGroups == null) {
      r.matchedLengthGroups = new MatchedLengthGroups();
    }
    r.matchedLengthGroups.add(
        new MatchedLengthGroup(
            suggestion.name(),
            suggestion.netNames(),
            suggestion.defaultToleranceNm(),
            0.0,
            0L,
            r.getMeanderSelfSpacingFactor()));
  }

  /** Saves or updates a matched-length group from user-unit inputs. */
  public void saveGroup(
      String name,
      List<String> memberNetNames,
      double toleranceUser,
      double targetUser,
      double ratioTolerance,
      double minSelfSpacingFactor,
      double targetDelayPs,
      double tolerancePs,
      double phaseFrequencyHz) {
    long tolNm =
        toleranceUser > 0.0
            ? LengthUiUnits.userToNm(toleranceUser, communication(), transform)
            : 0L;
    long targetNm =
        targetUser > 0.0 ? LengthUiUnits.userToNm(targetUser, communication(), transform) : 0L;
    saveGroupRawNm(
        name,
        memberNetNames,
        tolNm,
        targetNm,
        ratioTolerance,
        minSelfSpacingFactor,
        targetDelayPs,
        tolerancePs,
        phaseFrequencyHz);
  }

  /**
   * Saves or updates a matched-length group using canonical nanometer bounds so delay/ratio edits
   * never suffer lossy {@code nm -> user -> double -> nm} drift.
   */
  public void saveGroupRawNm(
      String name,
      List<String> memberNetNames,
      long toleranceNm,
      long targetLengthNm,
      double ratioTolerance,
      double minSelfSpacingFactor,
      double targetDelayPs,
      double tolerancePs,
      double phaseFrequencyHz) {
    BoardRules r = rules();
    if (r == null) {
      return;
    }
    if (r.matchedLengthGroups == null) {
      r.matchedLengthGroups = new MatchedLengthGroups();
    }
    r.matchedLengthGroups.add(
        new MatchedLengthGroup(
            name,
            memberNetNames,
            Math.max(0L, toleranceNm),
            Math.max(0.0, ratioTolerance),
            Math.max(0L, targetLengthNm),
            Math.max(0.0, minSelfSpacingFactor),
            Math.max(0.0, targetDelayPs),
            Math.max(0.0, tolerancePs),
            Math.max(0.0, phaseFrequencyHz)));
  }

  public void removeGroup(String name) {
    BoardRules r = rules();
    if (r != null && r.matchedLengthGroups != null && name != null) {
      r.matchedLengthGroups.remove(name);
    }
  }

  /**
   * Builds rows for the Single Nets tab showing ONLY single nets with explicit length bounds or
   * standalone single-net meander overrides. Differential-pair legs carrying only auto-propagated
   * {@code 3W} meander constraints are intentionally excluded so they do not clutter Single Nets.
   */
  public List<SingleNetRow> buildSingleNetRows() {
    BoardRules r = rules();
    if (r == null || r.nets == null) {
      return List.of();
    }
    Map<String, List<Net>> byName = logicalNetsMap();
    List<SingleNetRow> rows = new ArrayList<>();
    for (List<Net> subnets : byName.values()) {
      Net primary = subnets.get(0);
      NetLengthConstraint explicit = primary.getExplicitLengthConstraint();
      boolean hasExplicitLen = explicit != null && explicit.isConstrained();
      boolean hasExplicitMeander = primary.hasExplicitMeanderConstraint();
      if (!hasExplicitLen && !hasExplicitMeander) {
        continue;
      }
      boolean isDiffPairLeg =
          r.differentialPairs != null && r.differentialPairs.findForNet(primary) != null;
      if (isDiffPairLeg && !hasExplicitLen) {
        continue;
      }
      double minBoard = hasExplicitLen ? explicit.minLength() : 0.0;
      double maxBoard = hasExplicitLen ? explicit.maxLength() : 0.0;
      TuningRuleAdvisor.LengthAdvice advice =
          TuningRuleAdvisor.evaluateNetLength(
              r, communication(), primary, null, minBoard, maxBoard);
      double currentUser =
          LengthUiUnits.boardToUser(primary.getLogicalEffectiveLengthBoardUnits(), transform);
      double minUser = minBoard > 0.0 ? LengthUiUnits.boardToUser(minBoard, transform) : 0.0;
      double maxUser = maxBoard > 0.0 ? LengthUiUnits.boardToUser(maxBoard, transform) : 0.0;
      double flightUser = LengthUiUnits.umToUser(advice.minFlightUm(), communication(), transform);
      boolean overMax = maxUser > 0.0 && currentUser > maxUser;
      String status =
          overMax
              ? "Over max (reroute)"
              : switch (advice.status()) {
                case IMPOSSIBLE_LENGTH -> "Impossible";
                case TIGHT_CORRIDOR -> "Tight";
                case CLAMPED_TO_DRC -> "Clamped";
                case OK -> "OK";
                case UNCONSTRAINED -> hasExplicitMeander ? "Meander only" : "Unconstrained";
              };
      String detail =
          overMax
              ? "Routed exceeds max; length tuner can only add meanders, not shorten traces."
              : advice.detail();
      String groupTag = findGroupMembershipLabel(primary.name);
      if (!groupTag.isEmpty()) {
        detail = detail + " [In group: " + groupTag + "]";
      }
      rows.add(
          new SingleNetRow(
              primary,
              primary.name,
              primary.getNetClass() != null ? primary.getNetClass().getName() : "",
              currentUser,
              minUser,
              maxUser,
              flightUser,
              hasExplicitLen,
              hasExplicitMeander,
              status,
              detail));
    }
    rows.sort(Comparator.comparing(SingleNetRow::netName, String.CASE_INSENSITIVE_ORDER));
    return rows;
  }

  /** Counts logical nets inheriting a length constraint solely from their {@code NetClass}. */
  public int countInheritedClassConstrainedNets() {
    BoardRules r = rules();
    if (r == null || r.nets == null) {
      return 0;
    }
    int count = 0;
    for (List<Net> subnets : logicalNetsMap().values()) {
      Net primary = subnets.get(0);
      if (primary.hasExplicitLengthConstraint()) {
        continue;
      }
      if (primary.getLengthConstraint().isConstrained()) {
        count++;
      }
    }
    return count;
  }

  /** Sets or clears explicit min/max trace length bounds on all logical subnets of a net. */
  public void setNetLengthConstraint(String netName, double minUser, double maxUser) {
    Net primary = findPrimaryNet(netName);
    if (primary == null) {
      return;
    }
    double minBoard = minUser > 0.0 ? LengthUiUnits.userToBoard(minUser, transform) : 0.0;
    double maxBoard = maxUser > 0.0 ? LengthUiUnits.userToBoard(maxUser, transform) : 0.0;
    if (maxBoard > 0.0 && minBoard > maxBoard) {
      throw new IllegalArgumentException("Minimum length cannot exceed maximum length.");
    }
    NetLengthConstraint constraint =
        (minBoard > 0.0 || maxBoard > 0.0)
            ? new NetLengthConstraint(minBoard, maxBoard)
            : NetLengthConstraint.UNCONSTRAINED;
    for (Net sub : logicalSubnets(netName)) {
      sub.setLengthConstraint(constraint.isConstrained() ? constraint : null);
    }
  }

  /** Clears both explicit length and meander constraints from all subnets of a net. */
  public void clearNetConstraint(String netName) {
    for (Net sub : logicalSubnets(netName)) {
      sub.setLengthConstraint(null);
      sub.setMeanderConstraint(null);
    }
  }

  /** Applies an explicit meander constraint to all logical subnets of a net. */
  public void setNetMeanderConstraint(String netName, NetMeanderConstraint constraint) {
    for (Net sub : logicalSubnets(netName)) {
      sub.setMeanderConstraint(constraint);
    }
  }

  /** Matches logical net names against a wildcard glob or {@code /regex/}. */
  public List<String> findMatchingNetNames(String patternText) {
    BoardRules r = rules();
    if (r == null || r.nets == null || patternText == null || patternText.isBlank()) {
      return List.of();
    }
    PatternCompileResult compiled = compilePatternDetailed(patternText.trim());
    if (!compiled.isValid()) {
      return List.of();
    }
    List<String> matches = new ArrayList<>();
    for (String logicalName : logicalNetsMap().keySet()) {
      if (compiled.pattern().matcher(logicalName).matches()) {
        matches.add(logicalName);
      }
    }
    matches.sort(String.CASE_INSENSITIVE_ORDER);
    return matches;
  }

  /** Performs a sorted, capped net search for the "+ Add Net Constraint..." dialog. */
  public SearchResult searchNetsDetailed(String query, int limit) {
    BoardRules r = rules();
    if (r == null || r.nets == null) {
      return new SearchResult(List.of(), 0);
    }
    int maxResults = Math.max(1, limit);
    String needle = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
    List<NetSearchHit> allMatches = new ArrayList<>();
    for (Map.Entry<String, List<Net>> entry : logicalNetsMap().entrySet()) {
      String name = entry.getKey();
      Net primary = entry.getValue().get(0);
      String className = primary.getNetClass() != null ? primary.getNetClass().getName() : "";
      if (!needle.isEmpty()
          && !name.toLowerCase(Locale.ROOT).contains(needle)
          && !className.toLowerCase(Locale.ROOT).contains(needle)) {
        continue;
      }
      boolean isPair =
          r.differentialPairs != null && r.differentialPairs.findForNet(primary) != null;
      double routed =
          LengthUiUnits.boardToUser(primary.getLogicalEffectiveLengthBoardUnits(), transform);
      double flight = estimateManhattanFlightUser(entry.getValue());
      allMatches.add(new NetSearchHit(name, className, routed, flight, isPair));
    }
    allMatches.sort(Comparator.comparing(NetSearchHit::netName, String.CASE_INSENSITIVE_ORDER));
    int total = allMatches.size();
    List<NetSearchHit> capped =
        total > maxResults
            ? List.copyOf(allMatches.subList(0, maxResults))
            : List.copyOf(allMatches);
    return new SearchResult(capped, total);
  }

  /** Convenience wrapper returning only the capped hit list. */
  public List<NetSearchHit> searchNets(String query, int limit) {
    return searchNetsDetailed(query, limit).hits();
  }

  public List<String> getAllLogicalNetNames() {
    List<String> names = new ArrayList<>(logicalNetsMap().keySet());
    names.sort(String.CASE_INSENSITIVE_ORDER);
    return names;
  }

  public Net findPrimaryNet(String logicalName) {
    List<Net> subs = logicalSubnets(logicalName);
    return subs.isEmpty() ? null : subs.get(0);
  }

  public List<Net> logicalSubnets(String logicalName) {
    BoardRules r = rules();
    if (r == null || r.nets == null || logicalName == null) {
      return List.of();
    }
    Collection<Net> exact = r.nets.get(logicalName);
    if (exact != null && !exact.isEmpty()) {
      return List.copyOf(exact);
    }
    List<Net> matches = new ArrayList<>();
    int maxNet = r.nets.maxNetNumber();
    for (int i = 1; i <= maxNet; i++) {
      Net n = r.nets.get(i);
      if (n != null && n.name != null && n.name.equalsIgnoreCase(logicalName)) {
        matches.add(n);
      }
    }
    return matches;
  }

  public void setMeanderSelfSpacingFactor(double factor) {
    if (rules() != null && Double.isFinite(factor) && factor > 0.0) {
      rules().setMeanderSelfSpacingFactor(factor);
    }
  }

  public void setEffectiveViaLengthUser(double valueUser) {
    if (rules() != null) {
      double boardLen = valueUser > 0.0 ? LengthUiUnits.userToBoard(valueUser, transform) : 0.0;
      rules().setEffectiveViaLength(boardLen);
    }
  }

  private String findGroupMembershipLabel(String netName) {
    BoardRules r = rules();
    if (r == null || r.matchedLengthGroups == null || netName == null) {
      return "";
    }
    List<String> groups = new ArrayList<>();
    for (MatchedLengthGroup g : r.matchedLengthGroups.all()) {
      if (g == null || g.netNames() == null) {
        continue;
      }
      for (String member : g.netNames()) {
        if (netName.equalsIgnoreCase(member)) {
          groups.add(g.name());
          break;
        }
      }
    }
    return String.join(", ", groups);
  }

  private void rememberOriginalClass(DifferentialPair pair) {
    if (pair == null || pair.positiveNet() == null || pair.positiveNet().getNetClass() == null) {
      return;
    }
    String key = pair.baseName().toLowerCase(Locale.ROOT);
    String currentClass = pair.positiveNet().getNetClass().getName();
    if (currentClass != null && !currentClass.startsWith("fr_diff_")) {
      originalPairClasses.putIfAbsent(key, currentClass);
    }
  }

  private Map<String, List<Net>> logicalNetsMap() {
    Map<String, List<Net>> result = new LinkedHashMap<>();
    BoardRules r = rules();
    if (r == null || r.nets == null) {
      return result;
    }
    int maxNet = r.nets.maxNetNumber();
    for (int i = 1; i <= maxNet; i++) {
      Net net = r.nets.get(i);
      if (net == null || !Nets.isNormalNetNumber(net.netNumber) || net.name == null) {
        continue;
      }
      result.computeIfAbsent(net.name, _ -> new ArrayList<>()).add(net);
    }
    return result;
  }

  private double estimateManhattanFlightUser(List<Net> subnets) {
    double minX = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    for (Net sub : subnets) {
      for (Pin pin : sub.getPins()) {
        var center = pin.getCenter();
        if (center == null) {
          continue;
        }
        var fp = center.toFloat();
        minX = Math.min(minX, fp.x);
        maxX = Math.max(maxX, fp.x);
        minY = Math.min(minY, fp.y);
        maxY = Math.max(maxY, fp.y);
      }
    }
    if (!Double.isFinite(minX)) {
      return 0.0;
    }
    return LengthUiUnits.boardToUser((maxX - minX) + (maxY - minY), transform);
  }

  private static String summarizeMembers(List<String> names) {
    if (names == null || names.isEmpty()) {
      return "0 nets";
    }
    int previewCount = Math.min(3, names.size());
    String preview = String.join(", ", names.subList(0, previewCount));
    if (names.size() > previewCount) {
      return names.size() + " nets: " + preview + ", ...";
    }
    return names.size() + " nets: " + preview;
  }

  static Pattern compilePattern(String raw) {
    return compilePatternDetailed(raw).pattern();
  }

  static PatternCompileResult compilePatternDetailed(String raw) {
    if (raw == null || raw.isBlank()) {
      return new PatternCompileResult(null, "Empty pattern");
    }
    try {
      if (raw.startsWith("/") && raw.endsWith("/")) {
        if (raw.length() <= 2) {
          return new PatternCompileResult(null, "Regex cannot be empty");
        }
        return new PatternCompileResult(
            Pattern.compile(raw.substring(1, raw.length() - 1), Pattern.CASE_INSENSITIVE), null);
      }
      StringBuilder regex = new StringBuilder("^");
      for (int i = 0; i < raw.length(); i++) {
        char ch = raw.charAt(i);
        switch (ch) {
          case '*' -> regex.append(".*");
          case '?' -> regex.append('.');
          case '[' -> {
            int close = raw.indexOf(']', i + 1);
            if (close > i + 1) {
              regex.append(raw, i, close + 1);
              i = close;
            } else {
              regex.append("\\[");
            }
          }
          default -> {
            if ("\\.^$+(){}|".indexOf(ch) >= 0) {
              regex.append('\\');
            }
            regex.append(ch);
          }
        }
      }
      regex.append('$');
      return new PatternCompileResult(
          Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE), null);
    } catch (PatternSyntaxException ex) {
      return new PatternCompileResult(null, "Invalid pattern: " + ex.getDescription());
    }
  }
}
