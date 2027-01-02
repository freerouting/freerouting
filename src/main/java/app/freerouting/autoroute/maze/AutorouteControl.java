package app.freerouting.autoroute.maze;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.RouterSettings;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;

/** Structure for controlling the autoroute algorithm. */
public class AutorouteControl {

  public final RouterSettings settings;

  /** The horizontal and vertical trace costs on each layer. */
  public final ExpansionCostFactor[] traceCosts;

  public final double[] bendCosts;
  public final boolean withNeckdown;

  /** The area-dependent widths and clearances of the net, or null if it has none. */
  public AreaRouting areaRouting;

  /** Whether the generic neckdown may narrow traces on {@code layer}. */
  public boolean neckdownOn(int layer) {
    return withNeckdown && (areaRouting == null || areaRouting.genericNeckdownAllowed(layer));
  }

  /** The compensated half width that divides {@code door} into sections. */
  public int doorHalfWidth(app.freerouting.autoroute.expansion.ExpansionDoor door, int layer) {
    return areaRouting == null
        ? compensatedTraceHalfWidth[layer]
        : areaRouting.doorHalfWidth(door, layer);
  }

  /** How much less than the full compensated half width a trace needs at {@code p}. */
  public int areaSaving(int layer, FloatPoint p) {
    return areaRouting == null ? 0 : areaRouting.saving(layer, p);
  }

  /** How much less than the full compensated half width a trace needs in {@code shape}. */
  public int areaSaving(int layer, app.freerouting.geometry.planar.TileShape shape) {
    return areaRouting == null ? 0 : areaRouting.saving(layer, shape);
  }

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
   * Maximum door expansions allowed in a single connection search, or Integer.MAX_VALUE for
   * unlimited.
   */
  public int maxDoorExpansions = Integer.MAX_VALUE;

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

  /** Optional target location for directional via bias (e.g. mutual-inductance coupling). */
  public FloatPoint directionalViaBiasTarget;

  /** Weight multiplier for directional via bias penalty (default 0.0 = disabled). */
  public double directionalViaBiasWeight = 0.0;

  /** Erik Gavriluk (freerouting.net): retry a failed fanout escape without the distance window. */
  public boolean ignoreEscapeWindow;

  /** Normally true, if the autorouter contains no fanout pass. */
  public boolean removeUnconnectedVias;

  /** The possible (partial) vias, which can be used by the autorouter. */
  public ViaRule viaRule;

  /** The currently used net number in the autoroute algorithm. */
  public int netNumber;

  /** Partner net number when routing a differential pair member, or -1 if single-ended. */
  public int coupledPartnerNetNumber = -1;

  /** Target edge-to-edge coupled gap in board units, or 0 if unconstrained. */
  public int coupledGapBoardUnits = 0;

  /** Maximum allowed uncoupled breakout length in board units, or 0 if unconstrained. */
  public double coupledMaxUncoupledLengthBoardUnits = 0.0;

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
    viasAllowed = settings.getViasAllowed();
    viaRadii = new double[layerCount];
    addViaCosts = new ViaCost[layerCount];
    this.bendCosts = new double[layerCount];
    for (int i = 0; i < layerCount; i++) {
      this.bendCosts[i] = settings.getBendCost(i);
    }

    for (int i = 0; i < layerCount; i++) {
      addViaCosts[i] = new ViaCost(layerCount);
      boolean activeSetting = settings.getLayerActive(i);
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
    directionalViaBiasTarget = null;
    directionalViaBiasWeight = 0.0;
    removeUnconnectedVias = true;
    withNeckdown = settings.getAutomaticNeckdown();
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
    areaRouting = AreaRouting.create(this, board);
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
    this.viaInfos = new ViaMask[viaRule.viaCount()];
    this.attachSmdAllowed = false;
    for (int i = 0; i < viaRule.viaCount(); i++) {
      ViaInfo currentVia = viaRule.getVia(i);
      if (currentVia.attachSmdAllowed()) {
        this.attachSmdAllowed = true;
      }
      Padstack currentViaPadstack = currentVia.getPadstack();
      int fromLayer = currentViaPadstack.fromLayer();
      int toLayer = currentViaPadstack.toLayer();
      for (int j = fromLayer; j <= toLayer; j++) {
        ConvexShape currentShape = currentViaPadstack.getShape(j);
        double currentRadius;
        if (currentShape != null) {
          currentRadius = 0.5 * currentShape.maxWidth();
        } else {
          currentRadius = 0;
        }
        this.viaRadii[j] = Math.max(this.viaRadii[j], currentRadius);
      }
      viaInfos[i] = new ViaMask(fromLayer, toLayer, currentVia.attachSmdAllowed());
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
        this.viaInfos[i] = new ViaMask(this.viaInfos[i].fromLayer, this.viaInfos[i].toLayer, true);
      }
    }

    for (int j = 0; j < this.layerCount; j++) {
      this.viaRadii[j] = Math.max(this.viaRadii[j], traceHalfWidth[j]);
      this.maxViaRadius = Math.max(this.maxViaRadius, this.viaRadii[j]);
    }
    double viaCostFactor = this.maxViaRadius;
    viaCostFactor = Math.max(viaCostFactor, 1);
    if (pureSmdNet) {
      // Pure SMD boards need a much cheaper via escape to avoid exhausting the local pad channel
      // before the search commits to a layer change.
      double factor =
          this.settings != null
                  && this.settings.autorouter != null
                  && this.settings.autorouter.smdNetViaCostFactor != null
              ? this.settings.autorouter.smdNetViaCostFactor
              : 0.1;
      viaCostFactor *= factor;
    }
    minNormalViaCost = viaCosts * viaCostFactor;
    minCheapViaCost = 0.8 * minNormalViaCost;
    applySignalLayerViaSurcharge(board, viaCosts, netNumber, viaCostFactor);
  }

  /**
   * Distinguishes the two kinds of vias of a plane net. A via that drops from a signal layer into a
   * plane of the net costs {@code settings.getPlaneViaCosts()}, while a via between two signal
   * layers costs {@code settings.getViaCosts()}. The base via cost is set to the cheaper of the two
   * so that the destination distance stays an admissible lower bound, and the difference is charged
   * through {@link #addViaCosts} on the more expensive layer pairs.
   */
  private void applySignalLayerViaSurcharge(
      RoutingBoard board, int viaCosts, int netNumber, double viaCostFactor) {
    for (int i = 0; i < layerCount; i++) {
      Arrays.fill(addViaCosts[i].toLayer, 0);
    }
    if (settings == null || netNumber <= 0) {
      return;
    }
    boolean[] planeLayer = new boolean[layerCount];
    boolean anyPlane = false;
    for (ConductionArea area : board.getConductionAreas()) {
      int layer = area.getLayer();
      if (layer >= 0
          && layer < layerCount
          && !board.layerStructure.layers[layer].isSignal
          && area.containsNet(netNumber)) {
        planeLayer[layer] = true;
        anyPlane = true;
      }
    }
    if (!anyPlane) {
      return;
    }
    Net net =
        board.rules != null && board.rules.nets != null ? board.rules.nets.get(netNumber) : null;
    boolean routedFirst = net != null && net.isRoutedFirst();
    int signalCost = routedFirst ? settings.getPriorityViaCosts() : settings.getViaCosts();
    int planeCost = settings.getPlaneViaCosts();
    int baseCost = Math.min(signalCost, planeCost);
    minNormalViaCost = baseCost * viaCostFactor;
    minCheapViaCost = 0.8 * minNormalViaCost;

    int signalSurcharge = (int) Math.round((signalCost - baseCost) * viaCostFactor);
    int planeSurcharge = (int) Math.round((planeCost - baseCost) * viaCostFactor);

    for (int i = 0; i < layerCount; i++) {
      for (int j = 0; j < layerCount; j++) {
        if (i != j) {
          boolean touchesPlane = planeLayer[i] || planeLayer[j];
          addViaCosts[i].toLayer[j] = touchesPlane ? planeSurcharge : signalSurcharge;
        }
      }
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

    final int fromLayer;
    final int toLayer;
    final boolean attachSmdAllowed;

    ViaMask(int fromLayer, int toLayer, boolean attachSmdAllowed) {
      this.fromLayer = fromLayer;
      this.toLayer = toLayer;
      this.attachSmdAllowed = attachSmdAllowed;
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
