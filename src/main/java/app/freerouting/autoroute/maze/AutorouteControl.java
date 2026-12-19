package app.freerouting.autoroute.maze;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.Point;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaKind;
import app.freerouting.rules.ViaPolicy;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.RouterSettings;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** Structure for controlling the autoroute algorithm. */
public class AutorouteControl {

  public final RouterSettings settings;

  /** The horizontal and vertical trace costs on each layer. */
  public final ExpansionCostFactor[] traceCosts;

  public final double[] bendCosts;
  public final boolean withNeckdown;

  /** Defines for each layer, if it may be used for routing. */
  public final boolean[] layerActive;

  public final int layerCount;

  /** The currently used trace half widths in the autoroute algorithm on each layer. */
  public final int[] traceHalfWidth;

  /**
   * The currently used compensated trace half widths in the autoroute algorithm on each layer.
   * Equal to traceHalfWidth if no clearance compensation is used.
   */
  public final int[] compensatedTraceHalfWidth;

  /**
   * The clearance offset for traces in free-space expansion rooms on each layer. This accounts for
   * compensated trace half-width, search tolerance, and the insertion clearance safety margin so
   * that planned corners stay outside insertion's forbidden envelope.
   */
  public final int[] traceClearanceOffset;

  public final double[] viaRadii;

  /** The additional costs to min_normal via_cost for inserting a via between 2 layers. */
  public final ViaCost[] addViaCosts;

  /** The currently used clearance class for traces in the autoroute algorithm. */
  public int traceClearanceClassIndex;

  /** True, if layer change by inserting of vias is allowed. */
  public boolean viasAllowed;

  /**
   * True, if blind vias (connecting one outer layer to inner layers) may be placed during routing.
   */
  public final boolean blindViasAllowed;

  /** True, if buried vias (spanning only inner layers) may be placed during routing. */
  public final boolean buriedViasAllowed;

  /** True, if adjacent-layer laser microvias may be placed during routing. */
  public final boolean microviasAllowed;

  /** True, if coaxial stacked microvias across adjacent spans are allowed during routing. */
  public final boolean stackedMicroviasAllowed;

  /** Deduplicated active drill spans for the current net's enabled via masks. */
  public ViaSpan[] activeDrillSpans = new ViaSpan[0];

  /** True on layer {@code l} when at least one enabled via mask covers {@code l}. */
  public final boolean[] layerReachableByAnyVia;

  /** Cached per-layer plane membership for the active net. */
  public boolean[] activeNetPlaneLayers;

  /** Cached SMD cost factor for the active net. */
  public double activeSmdCostFactor = 1.0;

  /** True, if vias may drill to the pad of SMD pins. */
  public boolean attachSmdAllowed;

  /** True, if vias may sit directly in SMD pads of their own net. */
  public final boolean viaInPad;

  /** True, if vias may touch SMD pads of their own net with drill hole outside. */
  public final boolean viaTouchingPad;

  /**
   * True, if free pieces containing SMD pads also offer their centre of gravity as via candidate.
   */
  public final boolean centreOfGravityViaCandidate;

  /** Extra cost for fanout vias inside own-net pad clearance. */
  public final double fanoutViaPadGap;

  /** The minimum cost value of all normal vias. */
  public double minNormalViaCost;

  public boolean ripupAllowed;
  public int ripupCosts;
  public int ripupPassNo;

  /**
   * Nets whose traces and vias this search may not rip: the routed net was moved aside for them in
   * an earlier pass (see the batch autorouter's rip-up memory). Empty by default.
   */
  public Set<Integer> netsNotToRip = Collections.emptySet();

  /** If true, the autoroute algorithm completes after the first drill. */
  public boolean isFanout;

  /** Source pin name for targeted fanout diagnostics. */
  public String fanoutStartPinName;

  /** Source pin center for targeted fanout diagnostics. */
  public Point fanoutStartPinCenter;

  /** Source pin layer for targeted fanout diagnostics and limits. */
  public int fanoutStartPinLayer = -1;

  /** Erik Gavriluk (freerouting.net): retry a failed fanout escape without the distance window. */
  public boolean ignoreEscapeWindow;

  /** Normally true, if the autorouter contains no fanout pass. */
  public boolean removeUnconnectedVias;

  /** The possible (partial) vias, which can be used by the autorouter. */
  public ViaRule viaRule;

  /** The currently used net number in the autoroute algorithm. */
  public int netNumber;

  /** The currently used clearance class for vias in the autoroute algorithm. */
  public int viaClearanceClass;

  /** The array of possible via ranges used by the autorouter. */
  public ViaMask[] viaInfos;

  /** The lower bound for the first layer of vias. */
  public int viaLowerBound;

  /** The upper bound for the last layer of vias. */
  public int viaUpperBound;

  public double maxViaRadius;

  /** The width of the region around changed traces, where traces are pulled tight. */
  public int tidyRegionWidth;

  /** The pull tight accuracy of traces. */
  public int pullTightAccuracy;

  /** The maximum recursion depth for shoving traces. */
  public int maxShoveTraceRecursionDepth;

  /** The maximum recursion depth for shoving obstacles. */
  public int maxShoveViaRecursionDepth;

  /** The maximum recursion depth for traces springing over obstacles. */
  public int maxSpringOverRecursionDepth;

  /** The minimal cost value of all cheap vias. */
  public double minCheapViaCost;

  /** Creates a new instance of AutorouteControl for the input net. */
  public AutorouteControl(RoutingBoard board, int netNumber, RouterSettings settings) {
    this(board, settings, settings.getTraceCosts());
    initNet(netNumber, board, settings.getViaCosts());
  }

  /** Creates a new instance of AutorouteControl for the input net. */
  public AutorouteControl(
      RoutingBoard board,
      int netNumber,
      RouterSettings settings,
      int viaCosts,
      ExpansionCostFactor[] traceCosts) {
    this(board, settings, traceCosts);
    initNet(netNumber, board, viaCosts);
  }

  /** Creates a new instance of AutorouteControl. */
  private AutorouteControl(
      RoutingBoard board, RouterSettings settings, ExpansionCostFactor[] traceCosts) {
    this.settings = settings;
    this.viaInPad =
        settings != null
            && settings.autorouter != null
            && Boolean.TRUE.equals(settings.autorouter.viaInPad);
    this.viaTouchingPad =
        settings != null
            && settings.autorouter != null
            && Boolean.TRUE.equals(settings.autorouter.viaTouchingPad);
    this.fanoutViaPadGap =
        (settings != null
                && settings.autorouter != null
                && settings.autorouter.fanoutViaPadGap != null)
            ? Math.max(0, settings.autorouter.fanoutViaPadGap)
            : 0;
    this.centreOfGravityViaCandidate =
        (settings != null
                && settings.autorouter != null
                && settings.autorouter.viaCentreOfGravity != null)
            ? settings.autorouter.viaCentreOfGravity
            : !viaInPad;
    layerCount = board.getLayerCount();
    traceHalfWidth = new int[layerCount];
    compensatedTraceHalfWidth = new int[layerCount];
    traceClearanceOffset = new int[layerCount];
    layerActive = new boolean[layerCount];
    layerReachableByAnyVia = new boolean[layerCount];
    activeNetPlaneLayers = new boolean[layerCount];
    viasAllowed = settings == null || settings.getViasAllowed();
    blindViasAllowed = (settings == null || settings.getBlindViasAllowed()) && layerCount >= 3;
    buriedViasAllowed = (settings == null || settings.getBuriedViasAllowed()) && layerCount >= 4;
    microviasAllowed = (settings == null || settings.getMicroviasAllowed()) && layerCount >= 3;
    stackedMicroviasAllowed =
        settings != null && settings.getStackedMicroviasAllowed() && microviasAllowed;
    viaRadii = new double[layerCount];
    addViaCosts = new ViaCost[layerCount];
    this.bendCosts = new double[layerCount];
    for (int i = 0; i < layerCount; i++) {
      this.bendCosts[i] = settings != null ? settings.getBendCost(i) : 0.0;
    }

    for (int i = 0; i < layerCount; i++) {
      addViaCosts[i] = new ViaCost(layerCount);
      boolean activeSetting = settings == null || settings.getLayerActive(i);
      if (!board.layerStructure.layers[i].isSignal && activeSetting) {
        FRLogger.warn(
            "Layer '"
                + board.layerStructure.layers[i].name
                + "' is a dedicated power plane and cannot be routed. "
                + "Forcing active state to false.");
        layerActive[i] = false;
      } else {
        layerActive[i] = activeSetting;
      }
    }
    isFanout = false;
    fanoutStartPinName = null;
    fanoutStartPinCenter = null;
    fanoutStartPinLayer = -1;
    removeUnconnectedVias = true;
    withNeckdown = settings != null && settings.getAutomaticNeckdown();
    tidyRegionWidth = Integer.MAX_VALUE;
    pullTightAccuracy = 500;
    maxShoveTraceRecursionDepth = 20;
    maxShoveViaRecursionDepth = 8;
    maxSpringOverRecursionDepth = 8;
    for (int i = 0; i < layerCount; i++) {
      for (int j = 0; j < layerCount; j++) {
        addViaCosts[i].toLayer[j] = 0;
      }
    }
    this.traceCosts = traceCosts;
    attachSmdAllowed = false;
    viaLowerBound = 0;
    viaUpperBound = layerCount;

    ripupAllowed = false;
    ripupCosts = 1000;
    ripupPassNo = 1;
  }

  /**
   * Whether a via of {@code viaInfo} may share copper with SMD pads of its own net: the via rule's
   * flag, or with {@code viaInPad} / {@code viaTouchingPad} the forced {@code attachSmdAllowed} as
   * well.
   */
  /** Returns the current via-type policy snapshot for this control instance. */
  public ViaPolicy viaPolicy() {
    return new ViaPolicy(
        this.blindViasAllowed,
        this.buriedViasAllowed,
        this.microviasAllowed,
        this.stackedMicroviasAllowed,
        this.layerCount);
  }

  /** Returns true if {@code mask} is enabled under current via/blind/buried/microvia policies. */
  public boolean isViaMaskEnabled(ViaMask mask) {
    if (mask == null || !this.viasAllowed) {
      return false;
    }
    if (mask.fromLayer < 0 || mask.toLayer >= this.layerCount) {
      return false;
    }
    return mask.kind.isAllowed(viaPolicy());
  }

  /** Returns true if {@code padstack} is allowed under current via-type policies. */
  public boolean isViaPadstackAllowed(Padstack padstack) {
    if (padstack == null) {
      return false;
    }
    return ViaKind.classify(padstack).isAllowed(viaPolicy());
  }

  /**
   * Returns the smallest non-zero radius among enabled {@link ViaMask}s matching {@code [fromLayer,
   * toLayer]} on {@code layer}, falling back to {@code viaRadii[layer]}.
   */
  public double minRadiusOnLayerForSpan(int fromLayer, int toLayer, int layer) {
    if (this.viaInfos == null || layer < 0 || layer >= this.layerCount) {
      return 0.0;
    }
    double best = Double.MAX_VALUE;
    for (ViaMask mask : this.viaInfos) {
      if (isViaMaskEnabled(mask)
          && mask.fromLayer == fromLayer
          && mask.toLayer == toLayer
          && layer >= mask.fromLayer
          && layer <= mask.toLayer) {
        double r = mask.layerRadii[layer];
        if (r > 0.0 && r < best) {
          best = r;
        }
      }
    }
    return best < Double.MAX_VALUE
        ? Math.max(best, this.traceHalfWidth[layer])
        : this.viaRadii[layer];
  }

  /** Computes the non-negative surcharge above {@link #minNormalViaCost} for {@code mask}. */
  public int maskSurcharge(ViaMask mask, int fromLayer, int toLayer) {
    boolean touchesPlane =
        activeNetPlaneLayers != null
            && (activeNetPlaneLayers[fromLayer] || activeNetPlaneLayers[toLayer]);
    int unitCost = touchesPlane ? mask.planeCost : mask.normalCost;
    double totalCost = unitCost * Math.max(maskBaseRadius(mask), 1.0) * activeSmdCostFactor;
    return Math.max(0, (int) Math.round(totalCost - minNormalViaCost));
  }

  /** Returns the routing cost for {@code viaInfo} between {@code fromLayer} and {@code toLayer}. */
  public int viaCostForInfo(ViaInfo viaInfo, int fromLayer, int toLayer) {
    if (viaInfo == null || viaInfos == null) {
      return Integer.MAX_VALUE;
    }
    boolean touchesPlane =
        activeNetPlaneLayers != null
            && (activeNetPlaneLayers[fromLayer] || activeNetPlaneLayers[toLayer]);
    for (ViaMask mask : viaInfos) {
      if (viaRule != null && viaRule.getVia(mask.viaRuleIndex) == viaInfo) {
        return touchesPlane ? mask.planeCost : mask.normalCost;
      }
    }
    if (viaInfo.getPadstack() != null) {
      return switch (ViaKind.classify(viaInfo.getPadstack())) {
        case BLIND -> settings != null ? settings.getBlindViaCosts() : 65;
        case BURIED -> settings != null ? settings.getBuriedViaCosts() : 75;
        case MICROVIA -> settings != null ? settings.getMicroviaCosts() : 55;
        case THROUGH_HOLE -> settings != null ? settings.getViaCosts() : 50;
      };
    }
    return settings != null ? settings.getViaCosts() : 50;
  }

  public boolean viaAttachAllowed(ViaInfo viaInfo) {
    return viaInfo.attachSmdAllowed() || ((viaInPad || viaTouchingPad) && this.attachSmdAllowed);
  }

  /**
   * Whether a via of {@code viaInfo} may have its drill hole at {@code location}: always, except
   * under {@code viaTouchingPad} alone, where the hole must stay outside the own-net SMD pads it
   * overlaps.
   */
  public boolean viaHoleAllowed(
      RoutingBoard board, ViaInfo viaInfo, Point location, int[] netNumbers) {
    return !viaTouchingPad
        || viaInPad
        || viaInfo.attachSmdAllowed()
        || !app.freerouting.board.actions.ForcedViaInserter.holeInSmdPad(
            board, viaInfo.getPadstack(), location, netNumbers);
  }

  private static boolean isPureSmdNet(RoutingBoard board, int netNumber) {
    Collection<Item> netItems = board.getConnectableItems(netNumber);
    if (netItems.isEmpty()) {
      return false;
    }

    for (Item item : netItems) {
      if (!(item instanceof Pin pin) || pin.firstLayer() != pin.lastLayer()) {
        return false;
      }
    }

    return true;
  }

  private static boolean hasSmdPin(RoutingBoard board, int netNumber) {
    Collection<Item> netItems = board.getConnectableItems(netNumber);
    for (Item item : netItems) {
      if (item instanceof Pin pin && pin.firstLayer() == pin.lastLayer()) {
        return true;
      }
    }
    return false;
  }

  private void initNet(int netNumber, RoutingBoard board, int viaCosts) {
    this.netNumber = netNumber;
    Net currentNet = board.rules.nets.get(netNumber);
    NetClass currentNetClass;
    if (currentNet != null) {
      currentNetClass = currentNet.getNetClass();
      traceClearanceClassIndex = currentNetClass.getTraceClearanceClass();
      viaRule = currentNetClass.getViaRule();
    } else {
      traceClearanceClassIndex = 1;
      viaRule = board.rules.viaRules.firstElement();
      currentNetClass = null;
    }
    for (int i = 0; i < layerCount; i++) {
      if (netNumber > 0) {
        traceHalfWidth[i] = board.rules.getTraceHalfWidth(netNumber, i);
      } else {
        traceHalfWidth[i] = board.rules.getTraceHalfWidth(1, i);
      }
      compensatedTraceHalfWidth[i] =
          traceHalfWidth[i]
              + board.rules.clearanceMatrix.clearanceCompensationValue(traceClearanceClassIndex, i);
      int safetyMargin =
          board.rules.clearanceMatrix.getValue(
                  traceClearanceClassIndex, traceClearanceClassIndex, i, true)
              - board.rules.clearanceMatrix.getValue(
                  traceClearanceClassIndex, traceClearanceClassIndex, i, false);
      traceClearanceOffset[i] =
          compensatedTraceHalfWidth[i] + AutorouteEngine.TRACE_WIDTH_TOLERANCE + safetyMargin;
      if (currentNetClass != null && !currentNetClass.isActiveRoutingLayer(i)) {
        layerActive[i] = false;
      }
    }
    rebuildViaInfo(board, viaCosts, netNumber);
  }

  /**
   * Returns the width-safe clearance offset for traces on the specified layer in free-space
   * expansion rooms.
   */
  public int getTraceClearanceOffset(int layer) {
    if (layer < 0 || layer >= layerCount) {
      return 0;
    }
    return traceClearanceOffset[layer];
  }

  /** Recomputes the trace clearance offset for the specified layer against the given board. */
  public void updateTraceClearanceOffset(int layer, RoutingBoard board) {
    if (layer >= 0 && layer < layerCount && board != null && board.rules != null) {
      int safetyMargin =
          board.rules.clearanceMatrix.getValue(
                  traceClearanceClassIndex, traceClearanceClassIndex, layer, true)
              - board.rules.clearanceMatrix.getValue(
                  traceClearanceClassIndex, traceClearanceClassIndex, layer, false);
      traceClearanceOffset[layer] =
          compensatedTraceHalfWidth[layer] + AutorouteEngine.TRACE_WIDTH_TOLERANCE + safetyMargin;
    }
  }

  /** Rebuilds via info masks and costs for the specified board, via costs, and net. */
  public void rebuildViaInfo(RoutingBoard board, int viaCosts, int netNumber) {
    if (viaRule.viaCount() > 0) {
      this.viaClearanceClass = viaRule.getVia(0).getClearanceClassIndex();
    } else {
      this.viaClearanceClass = 1;
    }
    Arrays.fill(this.viaRadii, 0.0);
    this.maxViaRadius = 0.0;
    Arrays.fill(this.layerReachableByAnyVia, false);

    int settingsViaCosts = settings != null ? settings.getViaCosts() : viaCosts;
    int settingsPlaneCosts = settings != null ? settings.getPlaneViaCosts() : viaCosts;
    int settingsBlindCosts = settings != null ? settings.getBlindViaCosts() : viaCosts;
    int settingsBuriedCosts = settings != null ? settings.getBuriedViaCosts() : viaCosts;
    int settingsMicroviaCosts = settings != null ? settings.getMicroviaCosts() : viaCosts;
    int signalCost = viaCosts;
    int planeCost = settingsPlaneCosts;
    int blindSignalCost = settingsBlindCosts;
    int buriedSignalCost = settingsBuriedCosts;
    int microviaSignalCost = settingsMicroviaCosts;
    if (settings != null && viaCosts != settingsViaCosts && settingsViaCosts > 0) {
      if (viaCosts <= 0) {
        blindSignalCost = Math.max(0, viaCosts);
        buriedSignalCost = Math.max(0, viaCosts);
        microviaSignalCost = Math.max(0, viaCosts);
      } else {
        double scale = (double) viaCosts / settingsViaCosts;
        blindSignalCost = Math.max(1, (int) Math.round(settingsBlindCosts * scale));
        buriedSignalCost = Math.max(1, (int) Math.round(settingsBuriedCosts * scale));
        microviaSignalCost = Math.max(1, (int) Math.round(settingsMicroviaCosts * scale));
      }
    }
    int blindPlaneCost = Math.max(planeCost, blindSignalCost - Math.max(0, signalCost - planeCost));
    int buriedPlaneCost =
        Math.max(planeCost, buriedSignalCost - Math.max(0, signalCost - planeCost));
    int microviaPlaneCost =
        Math.max(planeCost, microviaSignalCost - Math.max(0, signalCost - planeCost));

    this.viaInfos = new ViaMask[viaRule.viaCount()];
    this.attachSmdAllowed = false;
    ViaPolicy policy = viaPolicy();
    for (int i = 0; i < viaRule.viaCount(); i++) {
      ViaInfo currentVia = viaRule.getVia(i);
      Padstack currentViaPadstack = currentVia.getPadstack();
      int fromLayer = currentViaPadstack.fromLayer();
      int toLayer = currentViaPadstack.toLayer();
      ViaKind kind = ViaKind.classify(currentViaPadstack);
      boolean enabled =
          this.viasAllowed && fromLayer >= 0 && toLayer < this.layerCount && kind.isAllowed(policy);
      if (enabled && currentVia.attachSmdAllowed()) {
        this.attachSmdAllowed = true;
      }
      double[] layerRadii = new double[this.layerCount];
      double maskMaxRadius = 0.0;
      for (int j = fromLayer; j <= toLayer; j++) {
        ConvexShape currentShape = currentViaPadstack.getShape(j);
        double currentRadius = currentShape != null ? 0.5 * currentShape.maxWidth() : 0.0;
        if (j >= 0 && j < this.layerCount) {
          layerRadii[j] = currentRadius;
          maskMaxRadius = Math.max(maskMaxRadius, currentRadius);
          if (enabled) {
            this.viaRadii[j] = Math.max(this.viaRadii[j], currentRadius);
            this.layerReachableByAnyVia[j] = true;
          }
        }
      }
      int maskNormalCost =
          switch (kind) {
            case BLIND -> blindSignalCost;
            case BURIED -> buriedSignalCost;
            case MICROVIA -> microviaSignalCost;
            case THROUGH_HOLE -> signalCost;
          };
      int maskPlaneCost =
          switch (kind) {
            case BLIND -> blindPlaneCost;
            case BURIED -> buriedPlaneCost;
            case MICROVIA -> microviaPlaneCost;
            case THROUGH_HOLE -> planeCost;
          };
      viaInfos[i] =
          new ViaMask(
              i,
              fromLayer,
              toLayer,
              currentVia.attachSmdAllowed(),
              kind,
              maskMaxRadius,
              layerRadii,
              maskNormalCost,
              maskPlaneCost);
    }

    boolean pureSmdNet = isPureSmdNet(board, netNumber);
    boolean hasSmd = hasSmdPin(board, netNumber);
    if (!this.attachSmdAllowed && layerCount > 1 && hasSmd) {
      // Nets containing SMD pins on multi-layer boards must be able to escape congested
      // component pads via layer transitions, even if the DSN marks padstacks as attach-off
      // or the net also connects to through-hole pins. This only relaxes the routing gate
      // for same-net fanout/escape; cross-net DRC remains governed by the padstack's attach flag.
      this.attachSmdAllowed = true;
      for (int i = 0; i < this.viaInfos.length; i++) {
        this.viaInfos[i] = this.viaInfos[i].withAttachSmdAllowed(true);
      }
    }

    for (int j = 0; j < this.layerCount; j++) {
      this.viaRadii[j] = Math.max(this.viaRadii[j], traceHalfWidth[j]);
      this.maxViaRadius = Math.max(this.maxViaRadius, this.viaRadii[j]);
    }

    this.activeNetPlaneLayers = detectPlaneLayers(board, netNumber);
    boolean anyPlane = false;
    for (boolean isPlane : this.activeNetPlaneLayers) {
      if (isPlane) {
        anyPlane = true;
        break;
      }
    }

    TreeSet<ViaSpan> spanSet = new TreeSet<>();
    for (ViaMask mask : this.viaInfos) {
      if (isViaMaskEnabled(mask) && hasAtLeastTwoReachableLayers(mask.fromLayer, mask.toLayer)) {
        spanSet.add(new ViaSpan(mask.fromLayer, mask.toLayer));
      }
    }
    this.activeDrillSpans = spanSet.toArray(new ViaSpan[0]);

    double smdFactor = 1.0;
    if (pureSmdNet) {
      // Pure SMD boards need a much cheaper via escape to avoid exhausting the local pad channel
      // before the search commits to a layer change.
      smdFactor =
          this.settings != null
                  && this.settings.autorouter != null
                  && this.settings.autorouter.smdNetViaCostFactor != null
              ? this.settings.autorouter.smdNetViaCostFactor
              : 0.1;
    }
    this.activeSmdCostFactor = smdFactor;

    double minMaskCost = Double.MAX_VALUE;
    for (ViaMask mask : this.viaInfos) {
      if (!isViaMaskEnabled(mask)) {
        continue;
      }
      double maskFactor = Math.max(maskBaseRadius(mask), 1.0) * smdFactor;
      int cheapestUnitCost = anyPlane ? Math.min(mask.normalCost, mask.planeCost) : mask.normalCost;
      minMaskCost = Math.min(minMaskCost, cheapestUnitCost * maskFactor);
    }

    if (minMaskCost == Double.MAX_VALUE) {
      minNormalViaCost = 0.0;
      minCheapViaCost = 0.0;
      for (int i = 0; i < layerCount; i++) {
        Arrays.fill(addViaCosts[i].toLayer, 0);
      }
      return;
    }

    minNormalViaCost = minMaskCost;
    minCheapViaCost = 0.8 * minNormalViaCost;
    applySignalLayerViaSurcharge(this.activeNetPlaneLayers, anyPlane, smdFactor);
  }

  private boolean hasAtLeastTwoReachableLayers(int fromLayer, int toLayer) {
    int minLayer = Math.max(0, fromLayer);
    int maxLayer = Math.min(this.layerCount - 1, toLayer);
    int reachable = 0;
    for (int l = minLayer; l <= maxLayer; l++) {
      if (this.layerActive[l]
          || (this.activeNetPlaneLayers != null && this.activeNetPlaneLayers[l])) {
        reachable++;
        if (reachable >= 2) {
          return true;
        }
      }
    }
    return false;
  }

  private double maskBaseRadius(ViaMask mask) {
    double radius = mask.maxRadius;
    for (int j = mask.fromLayer; j <= mask.toLayer; j++) {
      if (j >= 0 && j < this.layerCount) {
        radius = Math.max(radius, this.traceHalfWidth[j]);
      }
    }
    return radius;
  }

  private boolean[] detectPlaneLayers(RoutingBoard board, int netNumber) {
    boolean[] planeLayer = new boolean[layerCount];
    if (settings == null || netNumber <= 0) {
      return planeLayer;
    }
    for (ConductionArea area : board.getConductionAreas()) {
      int layer = area.getLayer();
      if (layer >= 0
          && layer < layerCount
          && !board.layerStructure.layers[layer].isSignal
          && area.containsNet(netNumber)) {
        planeLayer[layer] = true;
      }
    }
    return planeLayer;
  }

  /**
   * Populates {@link #addViaCosts} with non-negative surcharges above {@link #minNormalViaCost} so
   * destination distance remains strictly admissible across mixed via types and plane layers.
   */
  private void applySignalLayerViaSurcharge(
      boolean[] planeLayer, boolean anyPlane, double smdFactor) {
    for (int i = 0; i < layerCount; i++) {
      Arrays.fill(addViaCosts[i].toLayer, 0);
    }
    for (int i = 0; i < layerCount; i++) {
      for (int j = 0; j < layerCount; j++) {
        if (i == j) {
          continue;
        }
        int low = Math.min(i, j);
        int high = Math.max(i, j);
        boolean touchesPlane = anyPlane && (planeLayer[i] || planeLayer[j]);
        double bestPairCost = Double.MAX_VALUE;
        for (ViaMask mask : this.viaInfos) {
          if (isViaMaskEnabled(mask) && mask.fromLayer <= low && mask.toLayer >= high) {
            double factor = Math.max(maskBaseRadius(mask), 1.0) * smdFactor;
            int unitCost = touchesPlane ? mask.planeCost : mask.normalCost;
            bestPairCost = Math.min(bestPairCost, unitCost * factor);
          }
        }
        if (bestPairCost < Double.MAX_VALUE) {
          addViaCosts[i].toLayer[j] =
              Math.max(0, (int) Math.round(bestPairCost - minNormalViaCost));
        }
      }
    }
  }

  /** Layer span {@code [fromLayer, toLayer]} sorted deterministically. */
  public record ViaSpan(int fromLayer, int toLayer) implements Comparable<ViaSpan> {
    @Override
    public int compareTo(ViaSpan other) {
      int cmp = Integer.compare(this.fromLayer, other.fromLayer);
      return cmp != 0 ? cmp : Integer.compare(this.toLayer, other.toLayer);
    }
  }

  /** Horizontal and vertical costs for traces on a board layer. */
  public record ExpansionCostFactor(double horizontal, double vertical) {}

  /** Array of via costs from one layer to the other layers. */
  static final class ViaCost {

    public int[] toLayer;

    private ViaCost(int layerCount) {
      toLayer = new int[layerCount];
    }
  }

  static class ViaMask {

    final int viaRuleIndex;
    final int fromLayer;
    final int toLayer;
    final boolean attachSmdAllowed;
    final ViaKind kind;
    final double maxRadius;
    final double[] layerRadii;
    final int normalCost;
    final int planeCost;

    ViaMask(
        int viaRuleIndex,
        int fromLayer,
        int toLayer,
        boolean attachSmdAllowed,
        ViaKind kind,
        double maxRadius,
        double[] layerRadii,
        int normalCost,
        int planeCost) {
      this.viaRuleIndex = viaRuleIndex;
      this.fromLayer = fromLayer;
      this.toLayer = toLayer;
      this.attachSmdAllowed = attachSmdAllowed;
      this.kind = kind;
      this.maxRadius = maxRadius;
      this.layerRadii = layerRadii;
      this.normalCost = normalCost;
      this.planeCost = planeCost;
    }

    ViaMask withAttachSmdAllowed(boolean attach) {
      return new ViaMask(
          this.viaRuleIndex,
          this.fromLayer,
          this.toLayer,
          attach,
          this.kind,
          this.maxRadius,
          this.layerRadii,
          this.normalCost,
          this.planeCost);
    }
  }

  /**
   * Returns the user's {@code neck_width_um} as a trace half width in board units (clamped to at
   * least {@link app.freerouting.rules.BoardRules#getMinAllowedTraceHalfWidth()}), or the minimum
   * allowed trace half width (0 when unset) when {@code neck_width_um} is not set. No automatic
   * narrowing may go below this width.
   */
  public static int neckHalfWidth(RoutingBoard board, RouterSettings settings) {
    double neckWidthUm = settings.getNeckWidthUm();
    if (neckWidthUm <= 0) {
      return board.rules.getMinAllowedTraceHalfWidth();
    }
    int boardResolution = Math.max(1, board.communication.resolution);
    int neckWidth =
        (int)
            Math.round(
                Unit.scale(neckWidthUm * boardResolution, Unit.UM, board.communication.unit));
    return Math.max(Math.max(1, neckWidth / 2), board.rules.getMinAllowedTraceHalfWidth());
  }
}
