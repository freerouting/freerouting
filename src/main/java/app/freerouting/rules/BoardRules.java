package app.freerouting.rules;

import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.logger.FRLogger;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Vector;

/** Contains the rules and constraints required for items to be inserted into a routing board. */
public class BoardRules implements Serializable {

  /** The matrix describing the spacing restrictions between item clearance classes. */
  public final ClearanceMatrix clearanceMatrix;

  /** Describes the electrical nets on the board. */
  public final Nets nets;

  public final ViaInfos viaInfos = new ViaInfos();
  public final Vector<ViaRule> viaRules = new Vector<>();
  public final NetClasses netClasses = new NetClasses();
  public final DifferentialPairs differentialPairs = new DifferentialPairs();
  public MatchedLengthGroups matchedLengthGroups = new MatchedLengthGroups();
  public TuningProfiles tuningProfiles = new TuningProfiles();
  private final LayerStructure layerStructure;

  /** The angle restriction for traces: 90 degree, 45 degree or none. */
  private transient AngleRestriction traceAngleRestriction;

  /** If true, the router ignores conduction areas. */
  private boolean ignoreConduction = true;

  /** The smallest of all default trace half-widths. */
  private int minTraceHalfWidth;

  /** The biggest of all default trace half-widths. */
  private int maxTraceHalfWidth;

  /**
   * The minimum distance of the pad border to the first turn of a connected trace to a pin with
   * restricted exit directions. If the value is {@literal <}= 0, there are no exit restrictions.
   */
  private double pinEdgeToTurnDist;

  /**
   * Optional Specctra (effective_via_length ...) fallback per via in board units ({@code <= 0} if
   * unset).
   */
  private double effectiveViaLength;

  private static final long serialVersionUID = 3029478744858107286L;

  private boolean useSlowAutorouteAlgorithm;
  private int holeClearance;
  private int minHoleToHole;
  private Boolean exactCopper = true;
  private boolean viaInPad;
  private boolean viaTouchingPad;
  public transient double clearanceToleranceUm = 1.0;
  public transient java.util.Map<Integer, PinClearanceSource> pinClearanceSources;

  /**
   * Physical copper and dielectric stack used for impedance calculations. Null when the board
   * carries no stackup data. Serialized so board copies and undo keep the stackup. Older boards
   * that lack the field read it as {@code null}.
   */
  private BoardPhysicalStackup physicalStackup;

  /** RF setup results from the last load. Not part of the routing geometry. */
  private transient List<RfNetResult> rfNetResults = List.of();

  /**
   * Original class widths and routing layers captured before RF width derivation. Used to undo a
   * previous derivation when settings are applied again.
   */
  private transient java.util.Map<String, int[]> rfOriginalHalfWidths;

  private transient java.util.Map<String, boolean[]> rfOriginalActiveLayers;

  /**
   * Original item clearance classes captured before RF voltage clearance. Serialized so a deep copy
   * and a later re-apply can restore them.
   */
  private java.util.Map<Integer, Integer> rfOriginalItemClearance;

  /** Internal RF clearance class name to the clearance class name written on export. */
  private java.util.Map<String, String> rfClearanceExportNames;

  /** Clearance class count before RF voltage classes were appended. */
  private Integer rfClearanceClassCountBeforeVoltage;

  /** Original trace clearance class of each RF net that received a voltage class. */
  private java.util.Map<Integer, Integer> rfOriginalNetClearance;

  private java.util.List<String> rfDerivedViaRuleNames;
  private java.util.List<String> rfDerivedViaInfoNames;

  /** Creates a new instance of this class. */
  public BoardRules(LayerStructure layerStructure, ClearanceMatrix clearanceMatrix) {
    this.layerStructure = layerStructure;
    this.clearanceMatrix = clearanceMatrix;
    nets = new Nets();
    this.traceAngleRestriction = AngleRestriction.FORTYFIVE_DEGREE;

    this.minTraceHalfWidth = 100000;
    this.maxTraceHalfWidth = 100;
    this.holeClearance = 0;
    initDefaultMeanderConstraints(1000.0);
  }

  /** Returns the board layer structure used for clearance and stackup calculations. */
  public LayerStructure getLayerStructure() {
    return this.layerStructure;
  }

  /** Physical stackup used for impedance calculations, or {@code null} when none is known. */
  public BoardPhysicalStackup getPhysicalStackup() {
    return physicalStackup;
  }

  /** Stores the physical stackup used for impedance calculations. */
  public void setPhysicalStackup(BoardPhysicalStackup physicalStackup) {
    this.physicalStackup = physicalStackup;
  }

  /** KiCad zone and custom-rule inputs for the RF ground-copper warning. */
  private transient RfKiCadFillClearance.Inputs rfKiCadFillClearance;

  /** RF results from the last board setup, never {@code null}. */
  public List<RfNetResult> getRfNetResults() {
    return rfNetResults == null ? List.of() : rfNetResults;
  }

  /** Whether RF setup messages are written to the log. The second setup pass turns this off. */
  private transient boolean rfSetupLogging = true;

  /** KiCad fill-clearance inputs, or {@code null} when none were copied. */
  public RfKiCadFillClearance.Inputs getRfKiCadFillClearance() {
    return rfKiCadFillClearance;
  }

  /** Whether RF setup messages should be logged. */
  public boolean isRfSetupLogging() {
    return rfSetupLogging;
  }

  /** Enables or disables RF setup log messages. */
  public void setRfSetupLogging(boolean rfSetupLogging) {
    this.rfSetupLogging = rfSetupLogging;
  }

  /** Stores KiCad fill-clearance inputs used by the RF ground-copper warning. */
  public void setRfKiCadFillClearance(RfKiCadFillClearance.Inputs rfKiCadFillClearance) {
    this.rfKiCadFillClearance = rfKiCadFillClearance;
  }

  /** Stores RF results from board setup. */
  public void setRfNetResults(List<RfNetResult> rfNetResults) {
    this.rfNetResults = rfNetResults == null ? List.of() : List.copyOf(rfNetResults);
  }

  /** Original half-widths captured before RF derivation, or {@code null}. */
  public java.util.Map<String, int[]> getRfOriginalHalfWidths() {
    return rfOriginalHalfWidths;
  }

  /** Stores original half-widths captured before RF derivation. */
  public void setRfOriginalHalfWidths(java.util.Map<String, int[]> rfOriginalHalfWidths) {
    this.rfOriginalHalfWidths = rfOriginalHalfWidths;
  }

  /** Original active routing layers captured before RF derivation, or {@code null}. */
  public java.util.Map<String, boolean[]> getRfOriginalActiveLayers() {
    return rfOriginalActiveLayers;
  }

  /** Stores original active routing layers captured before RF derivation. */
  public void setRfOriginalActiveLayers(java.util.Map<String, boolean[]> rfOriginalActiveLayers) {
    this.rfOriginalActiveLayers = rfOriginalActiveLayers;
  }

  /** Original item clearance classes captured before RF voltage clearance, or {@code null}. */
  public java.util.Map<Integer, Integer> getRfOriginalItemClearance() {
    return rfOriginalItemClearance;
  }

  /** Stores original item clearance classes captured before RF voltage clearance. */
  public void setRfOriginalItemClearance(java.util.Map<Integer, Integer> rfOriginalItemClearance) {
    this.rfOriginalItemClearance = rfOriginalItemClearance;
  }

  /** Export names of internal RF clearance classes, or {@code null}. */
  public java.util.Map<String, String> getRfClearanceExportNames() {
    return rfClearanceExportNames;
  }

  /** Stores export names of internal RF clearance classes. */
  public void setRfClearanceExportNames(java.util.Map<String, String> rfClearanceExportNames) {
    this.rfClearanceExportNames = rfClearanceExportNames;
  }

  /**
   * Clearance class name written to DSN, SES and KiCad. Internal RF voltage classes map back to the
   * original clearance class name.
   */
  public String clearanceClassExportName(int clearanceClassIndex) {
    String name = clearanceMatrix.getName(clearanceClassIndex);
    if (name != null && rfClearanceExportNames != null) {
      String exported = rfClearanceExportNames.get(name);
      if (exported != null) {
        return exported;
      }
    }
    return name;
  }

  /** Clearance class count before RF voltage classes were appended, or {@code null}. */
  public Integer getRfClearanceClassCountBeforeVoltage() {
    return rfClearanceClassCountBeforeVoltage;
  }

  /** Stores the clearance class count before RF voltage classes were appended. */
  public void setRfClearanceClassCountBeforeVoltage(Integer rfClearanceClassCountBeforeVoltage) {
    this.rfClearanceClassCountBeforeVoltage = rfClearanceClassCountBeforeVoltage;
  }

  /** Original trace clearance class of RF nets that received a voltage class, or {@code null}. */
  public java.util.Map<Integer, Integer> getRfOriginalNetClearance() {
    return rfOriginalNetClearance;
  }

  /** Stores original trace clearance classes of RF nets that received a voltage class. */
  public void setRfOriginalNetClearance(java.util.Map<Integer, Integer> rfOriginalNetClearance) {
    this.rfOriginalNetClearance = rfOriginalNetClearance;
  }

  /** Names of via rules created for RF voltage clearance, or {@code null}. */
  public java.util.List<String> getRfDerivedViaRuleNames() {
    return rfDerivedViaRuleNames;
  }

  /** Stores names of via rules created for RF voltage clearance. */
  public void setRfDerivedViaRuleNames(java.util.List<String> rfDerivedViaRuleNames) {
    this.rfDerivedViaRuleNames = rfDerivedViaRuleNames;
  }

  /** Names of via definitions created for RF voltage clearance, or {@code null}. */
  public java.util.List<String> getRfDerivedViaInfoNames() {
    return rfDerivedViaInfoNames;
  }

  /** Stores names of via definitions created for RF voltage clearance. */
  public void setRfDerivedViaInfoNames(java.util.List<String> rfDerivedViaInfoNames) {
    this.rfDerivedViaInfoNames = rfDerivedViaInfoNames;
  }

  private final java.util.Map<MeanderPatternType, NetMeanderConstraint> defaultMeanderConstraints =
      new java.util.EnumMap<>(MeanderPatternType.class);
  private java.util.Set<MeanderPatternType> explicitMeanderConstraints = new java.util.HashSet<>();
  private transient double meanderSelfSpacingFactor = 3.0;

  /**
   * Initializes default length-tuning meander constraints for all pattern types using the given
   * millimeter-to-board scale factor, preserving any constraints explicitly configured from DSN.
   *
   * @param mmToBoardScale multiplier to convert millimeters to board coordinates
   */
  public void initDefaultMeanderConstraints(double mmToBoardScale) {
    for (MeanderPatternType type : MeanderPatternType.values()) {
      if (!this.explicitMeanderConstraints.contains(type)) {
        this.defaultMeanderConstraints.put(
            type, NetMeanderConstraint.createDefaultPreset(type, mmToBoardScale));
      }
    }
  }

  /**
   * Returns whether an explicit meander constraint was configured for the given pattern type.
   *
   * @param type the pattern type
   * @return true if an explicit constraint was set
   */
  public boolean hasExplicitMeanderConstraint(MeanderPatternType type) {
    return this.explicitMeanderConstraints.contains(type);
  }

  /**
   * Returns the default length-tuning meander constraint for the specified pattern type.
   *
   * @param type the pattern type (single track, diff pair, or diff pair skew)
   * @return the default meander constraint
   */
  public NetMeanderConstraint getDefaultMeanderConstraint(MeanderPatternType type) {
    MeanderPatternType key = (type != null) ? type : MeanderPatternType.SINGLE_TRACK;
    NetMeanderConstraint constraint = this.defaultMeanderConstraints.get(key);
    if (constraint != null) {
      return constraint;
    }
    return NetMeanderConstraint.createDefaultPreset(key, 1000.0);
  }

  /**
   * Sets the default length-tuning meander constraint for the specified pattern type.
   *
   * @param type the pattern type
   * @param constraint the constraint to set
   */
  public void setDefaultMeanderConstraint(
      MeanderPatternType type, NetMeanderConstraint constraint) {
    if (type != null && constraint != null) {
      this.defaultMeanderConstraints.put(type, constraint);
      this.explicitMeanderConstraints.add(type);
    }
  }

  /**
   * Resolves the effective length-tuning meander constraint for the given net, falling back from
   * net-specific to net-class to the board default.
   *
   * @param net the net to query
   * @param fallbackType pattern type to use if unconstrained
   * @return resolved NetMeanderConstraint
   */
  public NetMeanderConstraint getMeanderConstraint(Net net, MeanderPatternType fallbackType) {
    if (net != null) {
      if (net.hasExplicitMeanderConstraint()) {
        return net.getExplicitMeanderConstraint();
      }
      if (net.getNetClass() != null && net.getNetClass().hasMeanderConstraint()) {
        return net.getNetClass().getMeanderConstraint();
      }
    }
    return getDefaultMeanderConstraint(fallbackType);
  }

  /**
   * Resolves the effective length-tuning meander constraint for the given net, falling back from
   * net-specific to net-class to the board default constraint (DIFF_PAIR if the net belongs to a
   * registered differential pair, SINGLE_TRACK otherwise).
   *
   * @param net the net to query
   * @return resolved NetMeanderConstraint
   */
  public NetMeanderConstraint getMeanderConstraint(Net net) {
    MeanderPatternType defaultType =
        (net != null
                && this.differentialPairs != null
                && this.differentialPairs.findForNet(net) != null)
            ? MeanderPatternType.DIFF_PAIR
            : MeanderPatternType.SINGLE_TRACK;
    return getMeanderConstraint(net, defaultType);
  }

  /**
   * Returns the minimum meander leg center-to-center self-spacing multiplier in multiples of trace
   * width (default {@code 3.0}).
   */
  public double getMeanderSelfSpacingFactor() {
    return meanderSelfSpacingFactor;
  }

  /**
   * Sets the minimum meander leg center-to-center self-spacing multiplier in multiples of trace
   * width.
   */
  public void setMeanderSelfSpacingFactor(double factor) {
    if (Double.isFinite(factor) && factor >= 1.0) {
      this.meanderSelfSpacingFactor = factor;
    }
  }

  /** Gets the default item clearance class. */
  public static int defaultClearanceClass() {
    return 1;
  }

  /** Returns the clearance class used for items with no clearances. */
  public static int clearanceClassNone() {
    return 0;
  }

  /** Returns the trace half-width used for routing with the input net on the input layer. */
  public int getTraceHalfWidth(int netNumber, int layer) {
    Net currentNet = nets.get(netNumber);
    return Math.max(currentNet.getNetClass().getTraceHalfWidth(layer), minAllowedTraceHalfWidth);
  }

  /**
   * Returns true, if the trace widths used for routing for the input net are equal on all layers.
   * If {@code netNumber} {@literal <} 0, the default trace widths for all nets are checked.
   */
  public boolean traceWidthsAreLayerDependent(int netNumber) {
    int compareWidth = getTraceHalfWidth(netNumber, 0);
    for (int i = 1; i < this.layerStructure.layers.length; i++) {
      if (getTraceHalfWidth(netNumber, i) != compareWidth) {
        return true;
      }
    }
    return false;
  }

  /** Returns the smallest of all default trace half-widths. */
  public int getMinTraceHalfWidth() {
    return minTraceHalfWidth;
  }

  /**
   * Returns the smallest trace half-width of all net classes on the layers they route on, or {@link
   * #getMinTraceHalfWidth} if that is smaller. A width set on a net class only, by a {@code class}
   * rule of a DSN or rules file, a KiCad net class or the net class window, does not reach {@link
   * #getMinTraceHalfWidth}.
   *
   * <p>While the rules are read back from a stream, the board they point to can be read first and
   * insert its outline before the net classes are there: the outline then gets {@link
   * #getMinTraceHalfWidth}.
   */
  public int getMinNetClassTraceHalfWidth() {
    int result = minTraceHalfWidth;
    if (netClasses == null) {
      return result;
    }
    for (int i = 0; i < netClasses.count(); i++) {
      NetClass netClass = netClasses.get(i);
      for (int layer = 0; layer < netClass.layerCount(); layer++) {
        int halfWidth = netClass.getTraceHalfWidth(layer);
        if (halfWidth > 0 && netClass.isActiveRoutingLayer(layer)) {
          result = Math.min(result, halfWidth);
        }
      }
    }
    return result;
  }

  private AreaTraceRules areaTraceRules;

  /** The area-dependent trace widths and clearances, or null if the board has none. */
  public AreaTraceRules getAreaTraceRules() {
    return areaTraceRules;
  }

  /** Sets the area-dependent trace widths and clearances. */
  public void setAreaTraceRules(AreaTraceRules rules) {
    this.areaTraceRules = rules;
  }

  private int minAllowedTraceHalfWidth;

  /**
   * Erik Gavriluk (freerouting.net): returns the narrowest trace half-width allowed (0: no limit).
   */
  public int getMinAllowedTraceHalfWidth() {
    return minAllowedTraceHalfWidth;
  }

  /** Erik Gavriluk (freerouting.net): sets the narrowest trace half-width allowed (0: no limit). */
  public void setMinAllowedTraceHalfWidth(int value) {
    this.minAllowedTraceHalfWidth = Math.max(0, value);
  }

  /** Returns the biggest of all default trace half-widths. */
  public int getMaxTraceHalfWidth() {
    return maxTraceHalfWidth;
  }

  /** Returns the clearance around drilled holes. */
  public int getHoleClearance() {
    return holeClearance;
  }

  /** Sets the clearance around drilled holes. */
  public void setHoleClearance(int value) {
    this.holeClearance = Math.max(0, value);
  }

  /**
   * KiCad's hole-to-hole minimum (Board Setup min_hole_to_hole, router.hole_to_hole_um): the
   * edge-to-edge distance a via's drill keeps from every other drilled hole, of any net. It is the
   * only spacing between two vias of one net, whose copper keeps no clearance ({@link
   * HoleSpacing}). 0 means no minimum.
   */
  public int getMinHoleToHole() {
    return minHoleToHole;
  }

  /** Sets the hole-to-hole minimum ({@link #getMinHoleToHole()}). */
  public void setMinHoleToHole(int value) {
    this.minHoleToHole = Math.max(0, value);
  }

  /**
   * Whether to measure a pin's or via's copper (a circle, a pad polygon) where the search tree's
   * octagons overlap, instead of refusing the pair on the octagons.
   */
  public boolean isExactCopper() {
    return this.exactCopper == null || this.exactCopper;
  }

  /** Sets whether to use exact copper clearance. */
  public void setExactCopper(boolean value) {
    this.exactCopper = value;
  }

  /**
   * Whether a via may sit in an SMD pad of its own net, drill hole included ({@code
   * router.autorouter.via_in_pad}).
   */
  public boolean isViaInPad() {
    return this.viaInPad;
  }

  /**
   * Whether a via may overlap an SMD pad of its own net with its drill hole outside the pad ({@code
   * router.autorouter.via_touching_pad}).
   */
  public boolean isViaTouchingPad() {
    return this.viaTouchingPad;
  }

  /** Sets the via-in-pad permissions resolved from the router settings. */
  public void setViaInPad(boolean viaInPad, boolean viaTouchingPad) {
    this.viaInPad = viaInPad;
    this.viaTouchingPad = viaTouchingPad;
  }

  /** Changes the default trace half-width used for routing on the input layer. */
  public void setDefaultTraceHalfWidth(int layer, int value) {
    this.getDefaultNetClass().setTraceHalfWidth(layer, value);
    minTraceHalfWidth = Math.min(minTraceHalfWidth, value);
    maxTraceHalfWidth = Math.max(maxTraceHalfWidth, value);
  }

  /** Returns the default trace half-width used on the input layer. */
  public int getDefaultTraceHalfWidth(int layer) {
    return this.getDefaultNetClass().getTraceHalfWidth(layer);
  }

  /** Changes the default trace half-width used for routing on all layers to the input value. */
  public void setDefaultTraceHalfWidths(int value) {
    if (value <= 0) {
      FRLogger.warn("BoardRules.set_trace_half_widths: value out of range");
      return;
    }
    this.getDefaultNetClass().setTraceHalfWidth(value);
    minTraceHalfWidth = Math.min(minTraceHalfWidth, value);
    maxTraceHalfWidth = Math.max(maxTraceHalfWidth, value);
  }

  /** Returns the net rule used for all nets for which no special rule was set. */
  public NetClass getDefaultNetClass() {
    if (this.netClasses.count() <= 0) {
      // net rules not yet initialized
      this.createDefaultNetClass();
    }
    return this.netClasses.get(0);
  }

  /** Returns an empty new net rule with an internally created name. */
  public NetClass getNewNetClass() {
    NetClass result = this.netClasses.append(this.layerStructure, this.clearanceMatrix);
    result.setTraceClearanceClass(this.getDefaultNetClass().getTraceClearanceClass());
    result.setViaRule(this.getDefaultViaRule());
    result.setTraceHalfWidth(this.getDefaultNetClass().getTraceHalfWidth(0));
    return result;
  }

  /** Returns an empty new net rule with an internally created name. */
  public NetClass getNewNetClass(String name) {
    NetClass result =
        this.netClasses.append(name, this.layerStructure, this.clearanceMatrix, false);
    result.setTraceClearanceClass(this.getDefaultNetClass().getTraceClearanceClass());
    result.setViaRule(this.getDefaultViaRule());
    result.setTraceHalfWidth(this.getDefaultNetClass().getTraceHalfWidth(0));
    return result;
  }

  /**
   * Creates a default via rule for {@code netClass} with name {@code name}. If more than one via
   * info with the same layer range is found, only the via info with the smallest pad size is
   * inserted. Without any via info the rule is empty: the class routes without vias.
   */
  public void createDefaultViaRule(NetClass netClass, String name) {
    // Add the rule  containing all vias.
    ViaRule defaultRule = new ViaRule(name);
    int defaultViaClClass =
        netClass.defaultItemClearanceClasses.get(DefaultItemClearanceClasses.ItemClass.VIA);
    for (int i = 0; i < this.viaInfos.count(); i++) {
      ViaInfo currentViaInfo = this.viaInfos.get(i);
      if (currentViaInfo.getClearanceClassIndex() == defaultViaClClass) {
        Padstack currentPadstack = currentViaInfo.getPadstack();
        int currentFromLayer = currentPadstack.fromLayer();
        int currentToLayer = currentPadstack.toLayer();
        ViaInfo existingVia = defaultRule.getLayerRange(currentFromLayer, currentToLayer);
        if (existingVia != null) {
          ConvexShape newShape = currentPadstack.getShape(currentFromLayer);
          ConvexShape existingShape = existingVia.getPadstack().getShape(currentFromLayer);
          if (newShape.maxWidth() < existingShape.maxWidth()) {
            // The via with the smallest pad shape is preferred
            defaultRule.removeVia(existingVia);
            defaultRule.appendVia(currentViaInfo);
          }
        } else {
          defaultRule.appendVia(currentViaInfo);
        }
      }
    }
    this.viaRules.add(defaultRule);
    netClass.setViaRule(defaultRule);
  }

  /** Creates the default net class. */
  public void createDefaultNetClass() {
    // add the default net rule
    NetClass defaultNetClass =
        this.netClasses.append("default", this.layerStructure, this.clearanceMatrix, false);
    int defaultTraceHalfWidth = 1500;
    defaultNetClass.setTraceHalfWidth(defaultTraceHalfWidth);
    defaultNetClass.setTraceClearanceClass(1);
  }

  /** Appends a new net class initialized with default data and a default name. */
  public NetClass appendNetClass() {
    NetClass newClass = this.netClasses.append(this.layerStructure, this.clearanceMatrix);
    NetClass defaultClass = this.netClasses.get(0);
    newClass.setViaRule(defaultClass.getViaRule());
    newClass.setTraceHalfWidth(defaultClass.getTraceHalfWidth(0));
    newClass.setTraceClearanceClass(defaultClass.getTraceClearanceClass());
    return newClass;
  }

  /**
   * Appends a new net class initialized with default data and returns that class. If a class with
   * {@code name} exists, this class is returned without appending a new class.
   */
  public NetClass appendNetClass(String name) {
    NetClass foundClass = this.netClasses.get(name);
    if (foundClass != null) {
      return foundClass;
    }
    NetClass newClass =
        this.netClasses.append(name, this.layerStructure, this.clearanceMatrix, false);
    NetClass defaultClass = this.netClasses.get(0);
    newClass.defaultItemClearanceClasses =
        new DefaultItemClearanceClasses(defaultClass.defaultItemClearanceClasses);
    newClass.setViaRule(defaultClass.getViaRule());
    newClass.setTraceHalfWidth(defaultClass.getTraceHalfWidth(0));
    newClass.setTraceClearanceClass(defaultClass.getTraceClearanceClass());
    return newClass;
  }

  /** Returns the default via rule for routing, or null if no via rule exists. */
  public ViaRule getDefaultViaRule() {
    if (this.viaRules.isEmpty()) {
      return null;
    }
    return this.viaRules.getFirst();
  }

  /** Returns the via rule with the given name, or null if no such rule exists. */
  public ViaRule getViaRule(String name) {
    for (ViaRule currentRule : viaRules) {
      if (currentRule.name.equals(name)) {
        return currentRule;
      }
    }
    return null;
  }

  /**
   * Changes the clearance class index of all objects on the board with index {@code fromIndex} to
   * {@code toIndex}.
   */
  public void changeClearanceClassIndex(int fromIndex, int toIndex, Collection<Item> boardItems) {
    for (Item currentItem : boardItems) {
      if (currentItem.clearanceClassIndex() == fromIndex) {
        currentItem.setClearanceClassIndex(toIndex);
      }
    }

    for (int i = 0; i < this.netClasses.count(); i++) {
      NetClass currentNetClass = this.netClasses.get(i);
      if (currentNetClass.getTraceClearanceClass() == fromIndex) {
        currentNetClass.setTraceClearanceClass(toIndex);
      }
      for (DefaultItemClearanceClasses.ItemClass currentItemClass :
          DefaultItemClearanceClasses.ItemClass.values()) {
        if (currentNetClass.defaultItemClearanceClasses.get(currentItemClass) == fromIndex) {
          currentNetClass.defaultItemClearanceClasses.set(currentItemClass, toIndex);
        }
      }
    }

    for (int i = 0; i < this.viaInfos.count(); i++) {
      ViaInfo currentVia = this.viaInfos.get(i);
      if (currentVia.getClearanceClassIndex() == fromIndex) {
        currentVia.setClearanceClassIndex(toIndex);
      }
    }
  }

  /**
   * Removes the clearance class with number {@code index}. Returns false if that was not possible
   * because there were still items assigned to this class.
   */
  public boolean removeClearanceClass(int index, Collection<Item> boardItems) {
    for (Item currentItem : boardItems) {
      if (currentItem.clearanceClassIndex() == index) {
        return false;
      }
    }
    for (int i = 0; i < this.netClasses.count(); i++) {
      NetClass currentNetClass = this.netClasses.get(i);
      if (currentNetClass.getTraceClearanceClass() == index) {
        return false;
      }
      for (DefaultItemClearanceClasses.ItemClass currentItemClass :
          DefaultItemClearanceClasses.ItemClass.values()) {
        if (currentNetClass.defaultItemClearanceClasses.get(currentItemClass) == index) {
          return false;
        }
      }
    }

    for (int i = 0; i < this.viaInfos.count(); i++) {
      ViaInfo currentVia = this.viaInfos.get(i);
      if (currentVia.getClearanceClassIndex() == index) {
        return false;
      }
    }

    for (Item currentItem : boardItems) {
      if (currentItem.clearanceClassIndex() > index) {
        currentItem.setClearanceClassIndex(currentItem.clearanceClassIndex() - 1);
      }
    }

    for (int i = 0; i < this.netClasses.count(); i++) {
      NetClass currentNetClass = this.netClasses.get(i);
      if (currentNetClass.getTraceClearanceClass() > index) {
        currentNetClass.setTraceClearanceClass(currentNetClass.getTraceClearanceClass() - 1);
      }
      for (DefaultItemClearanceClasses.ItemClass currentItemClass :
          DefaultItemClearanceClasses.ItemClass.values()) {
        int currentClassNo = currentNetClass.defaultItemClearanceClasses.get(currentItemClass);
        if (currentClassNo > index) {
          currentNetClass.defaultItemClearanceClasses.set(currentItemClass, currentClassNo - 1);
        }
      }
    }

    for (int i = 0; i < this.viaInfos.count(); i++) {
      ViaInfo currentVia = this.viaInfos.get(i);
      if (currentVia.getClearanceClassIndex() > index) {
        currentVia.setClearanceClassIndex(currentVia.getClearanceClassIndex() - 1);
      }
    }
    this.clearanceMatrix.removeClass(index);
    return true;
  }

  /**
   * Returns the minimum distance between the pin border and the next corner of a connected trace
   * for a pin with connection restrictions. If the result is {@literal <}= 0, there are no exit
   * restrictions.
   */
  public double getPinEdgeToTurnDist() {
    return this.pinEdgeToTurnDist;
  }

  /**
   * Sets the minimum distance between the pin border and the next corner of a connected trace for a
   * pin with connection restrictions. If {@code value} is {@literal <}= 0, there are no exit
   * restrictions.
   */
  public void setPinEdgeToTurnDist(double value) {
    this.pinEdgeToTurnDist = value;
  }

  /** Returns whether the router ignores conduction areas. */
  public boolean getIgnoreConduction() {
    return this.ignoreConduction;
  }

  /** Sets whether the router should ignore conduction areas. */
  public void setIgnoreConduction(boolean value) {
    this.ignoreConduction = value;
  }

  /** The angle restriction for traces: 90 degree, 45 degree or none. */
  public AngleRestriction getTraceAngleRestriction() {
    return this.traceAngleRestriction;
  }

  /** Sets the angle restriction for traces: 90 degree, 45 degree or none. */
  public void setTraceAngleRestriction(AngleRestriction angleRestriction) {
    this.traceAngleRestriction = angleRestriction;
  }

  /**
   * If true, shapes of type Simplex are always used in the autorouter algorithm. If false, shapes
   * of type IntBox are used in 90 degree autorouting and shapes of type IntOctagon are used in 45
   * degree autorouting.
   */
  public boolean getUseSlowAutorouteAlgorithm() {
    return useSlowAutorouteAlgorithm;
  }

  /**
   * If true, shapes of type Simplex are always used in the autorouter algorithm. If false, shapes
   * of type IntBox are used in 90 degree autorouting and shapes of type IntOctagon are used in 45
   * degree autorouting.
   */
  public void setUseSlowAutorouteAlgorithm(boolean value) {
    useSlowAutorouteAlgorithm = value;
  }

  /**
   * Returns the Specctra flat {@code effective_via_length} fallback in board units ({@code <= 0} if
   * unset).
   */
  public double getEffectiveViaLength() {
    return this.effectiveViaLength;
  }

  /** Sets the Specctra flat {@code effective_via_length} fallback in board units. */
  public void setEffectiveViaLength(double value) {
    this.effectiveViaLength = (Double.isFinite(value) && value > 0.0) ? value : 0.0;
  }

  /** Returns the maximum diameter of the default via on its first and last layer. */
  public double getDefaultViaDiameter() {
    ViaRule defaultViaRule = this.getDefaultViaRule();
    if (defaultViaRule == null) {
      return 0;
    }
    if (defaultViaRule.viaCount() <= 0) {
      return 0;
    }
    Padstack viaPadstack = defaultViaRule.getVia(0).getPadstack();
    ConvexShape currentShape = viaPadstack.getShape(viaPadstack.fromLayer());
    double result = currentShape.maxWidth();
    currentShape = viaPadstack.getShape(viaPadstack.toLayer());
    return Math.max(result, currentShape.maxWidth());
  }

  /** Writes an instance of this class to a file. */
  private void writeObject(ObjectOutputStream stream) throws IOException {
    stream.defaultWriteObject();
    stream.writeInt(traceAngleRestriction.getValue());
  }

  /** Reads an instance of this class from a file. */
  private void readObject(ObjectInputStream stream) throws IOException, ClassNotFoundException {
    stream.defaultReadObject();
    int snapAngleNo = stream.readInt();
    this.traceAngleRestriction = AngleRestriction.valueOf(snapAngleNo);
    this.clearanceToleranceUm = 1.0;
    if (this.exactCopper == null) {
      this.exactCopper = Boolean.TRUE;
    }
    if (!(this.explicitMeanderConstraints instanceof java.util.HashSet)) {
      this.explicitMeanderConstraints =
          (this.explicitMeanderConstraints != null)
              ? new java.util.HashSet<>(this.explicitMeanderConstraints)
              : new java.util.HashSet<>();
    }
    if (!Double.isFinite(this.meanderSelfSpacingFactor) || this.meanderSelfSpacingFactor <= 0.0) {
      this.meanderSelfSpacingFactor = 3.0;
    }
    if (this.tuningProfiles == null) {
      this.tuningProfiles = new TuningProfiles();
    }
    if (this.matchedLengthGroups == null) {
      this.matchedLengthGroups = new MatchedLengthGroups();
    }
    this.rfNetResults = List.of();
  }
}
