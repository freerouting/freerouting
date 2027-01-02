package app.freerouting.rules;

import app.freerouting.board.actions.ItemInfoPrinter;
import app.freerouting.board.actions.ItemInfoPrinter.Printable;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Connectable;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.util.TextManager;
import java.io.Serializable;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Describes properties for an individual electrical net. */
public class Net implements Comparable<Net>, ItemInfoPrinter.Printable, Serializable {

  private static final long serialVersionUID = -9190109295479590428L;

  /** The name of the net. */
  public final String name;

  /**
   * Used only if a net is divided internally because of fromto rules for example For normal nets it
   * is always 1.
   */
  public final int subnetNumber;

  /** The unique strict positive number of the net. */
  public final int netNumber;

  /** The net list, where this net belongs to. */
  public final Nets netList;

  /** Indicates whether this net contains a power plane. */
  private boolean containsPlane;

  /** Whether this individual net is excluded from autorouting (e.g., via a routing scope). */
  private boolean ignoredByAutorouter;

  /** The routing rule of this net. */
  private NetClass netClass;

  /**
   * Optional explicit trace length constraint for this net, or null if inheriting from netClass.
   */
  private NetLengthConstraint lengthConstraint;

  /**
   * Optional explicit trace meander constraint for this net, or null if inheriting from netClass.
   */
  private NetMeanderConstraint meanderConstraint;

  /** RF quantities parsed from this net label, or {@code null} when the label has none. */
  private RfNetSpec labelRfSpec;

  /** Creates a new net. */
  public Net(String name, int subnetNumber, int number, Nets netList, boolean containsPlane) {
    this.name = name;
    this.subnetNumber = subnetNumber;
    this.netNumber = number;
    this.containsPlane = containsPlane;
    this.netList = netList;
    this.netClass = netList.getBoard().rules.getDefaultNetClass();
  }

  @Override
  public String toString() {
    return "Net #" + this.netNumber + " (" + this.name + ")";
  }

  /** Compares two nets by name, which is useful for displaying nets alphabetically. */
  @Override
  public int compareTo(Net other) {
    Objects.requireNonNull(other, "other net cannot be null");
    int res = this.name.compareToIgnoreCase(other.name);
    if (res != 0) {
      return res;
    }
    res = this.name.compareTo(other.name);
    if (res != 0) {
      return res;
    }
    res = Integer.compare(this.subnetNumber, other.subnetNumber);
    if (res != 0) {
      return res;
    }
    return Integer.compare(this.netNumber, other.netNumber);
  }

  /** Returns the class of this net. */
  public NetClass getNetClass() {
    return this.netClass;
  }

  /** True if the class of this net is routed first (router.autorouter.priority_net_classes). */
  public boolean isRoutedFirst() {
    return this.netClass != null && this.netClass.isRoutedFirst;
  }

  /** Returns {@code true} if this individual net is excluded from autorouting. */
  public boolean isIgnoredByAutorouter() {
    return this.ignoredByAutorouter;
  }

  /** Sets whether this individual net is excluded from autorouting. */
  public void setIgnoredByAutorouter(boolean ignoredByAutorouter) {
    this.ignoredByAutorouter = ignoredByAutorouter;
  }

  /** Sets the class of this net. */
  public void setClass(NetClass netClass) {
    this.netClass = netClass;
  }

  /** RF quantities parsed from this net label, or {@code null}. */
  public RfNetSpec getLabelRfSpec() {
    return labelRfSpec;
  }

  /** Stores RF quantities parsed from this net label. */
  public void setLabelRfSpec(RfNetSpec labelRfSpec) {
    this.labelRfSpec = labelRfSpec;
  }

  /**
   * Effective RF quantities: each value comes from the net label when the label has it, otherwise
   * from the net class. Returns {@code null} when neither source has any RF quantity.
   */
  public RfNetSpec getEffectiveRfSpec() {
    RfNetSpec classSpec = netClass != null ? netClass.getRfSpec() : null;
    RfNetSpec effective = RfNetSpec.prefer(labelRfSpec, classSpec);
    return effective.hasAnyValue() ? effective : null;
  }

  /**
   * Returns the minimum trace length of this net in board coordinate units. If no explicit
   * net-level restriction is set, falls back to the net class constraint. If {@literal <}= 0, there
   * is no minimal trace length restriction.
   */
  public double getMinimumTraceLength() {
    if (this.lengthConstraint != null && this.lengthConstraint.hasMin()) {
      return this.lengthConstraint.minLength();
    }
    return this.netClass != null ? this.netClass.getMinimumTraceLength() : 0.0;
  }

  /**
   * Sets the explicit minimum trace length of this net. If {@code value} is {@literal <}= 0, there
   * is no minimal trace length restriction at the net level.
   */
  public void setMinimumTraceLength(double value) {
    double currentMax = (this.lengthConstraint != null) ? this.lengthConstraint.maxLength() : 0.0;
    this.lengthConstraint = new NetLengthConstraint(value, currentMax);
  }

  /**
   * Returns the maximum trace length of this net in board coordinate units. If no explicit
   * net-level restriction is set, falls back to the net class constraint. If {@literal <}= 0, there
   * is no maximal trace length restriction.
   */
  public double getMaximumTraceLength() {
    if (this.lengthConstraint != null && this.lengthConstraint.hasMax()) {
      return this.lengthConstraint.maxLength();
    }
    return this.netClass != null ? this.netClass.getMaximumTraceLength() : 0.0;
  }

  /**
   * Sets the explicit maximum trace length of this net. If {@code value} is {@literal <}= 0, there
   * is no maximal trace length restriction at the net level.
   */
  public void setMaximumTraceLength(double value) {
    double currentMin = (this.lengthConstraint != null) ? this.lengthConstraint.minLength() : 0.0;
    this.lengthConstraint = new NetLengthConstraint(currentMin, value);
  }

  /**
   * Returns the effective length constraint of this net. Combines net-level explicit constraints
   * with inherited net class constraints where applicable.
   */
  public NetLengthConstraint getLengthConstraint() {
    return new NetLengthConstraint(getMinimumTraceLength(), getMaximumTraceLength());
  }

  /**
   * Sets the explicit length constraint for this net. Pass null or {@link
   * NetLengthConstraint#UNCONSTRAINED} to remove the explicit net-level constraint and inherit
   * entirely from the net class.
   */
  public void setLengthConstraint(NetLengthConstraint constraint) {
    this.lengthConstraint = constraint;
  }

  /**
   * Returns true if this net has an explicit net-level trace length constraint set, false if
   * inheriting entirely from its net class.
   */
  public boolean hasExplicitLengthConstraint() {
    return this.lengthConstraint != null && this.lengthConstraint.isConstrained();
  }

  /**
   * Returns the explicit net-level length constraint of this net, or null if unconstrained directly
   * at the net level.
   */
  public NetLengthConstraint getExplicitLengthConstraint() {
    return this.lengthConstraint;
  }

  /**
   * Returns the effective meander constraint of this net.
   *
   * <p>If this net defines an explicit meander constraint, it is returned. Otherwise, falls back to
   * the net class meander constraint if defined. If the net class has no constraint, falls back to
   * the board rules default meander preset (DIFF_PAIR if part of a differential pair, SINGLE_TRACK
   * otherwise).
   *
   * @return the effective meander constraint, never null
   */
  public NetMeanderConstraint getMeanderConstraint() {
    if (this.meanderConstraint != null && this.meanderConstraint.hasAnyConstraint()) {
      return this.meanderConstraint;
    }
    if (this.netClass != null && this.netClass.hasMeanderConstraint()) {
      return this.netClass.getMeanderConstraint();
    }
    if (this.netList != null
        && this.netList.getBoard() != null
        && this.netList.getBoard().rules != null) {
      return this.netList.getBoard().rules.getMeanderConstraint(this);
    }
    return NetMeanderConstraint.UNCONSTRAINED;
  }

  /**
   * Sets the explicit meander constraint for this net. Pass null or {@link
   * NetMeanderConstraint#UNCONSTRAINED} to remove the explicit net-level constraint and inherit
   * from the net class or board defaults.
   *
   * @param constraint the explicit constraint, or null to inherit
   */
  public void setMeanderConstraint(NetMeanderConstraint constraint) {
    this.meanderConstraint = constraint;
  }

  /**
   * Returns true if this net has an explicit net-level meander constraint set, false if inheriting.
   *
   * @return true if an explicit constraint is configured on this net
   */
  public boolean hasExplicitMeanderConstraint() {
    return this.meanderConstraint != null && this.meanderConstraint.hasAnyConstraint();
  }

  /**
   * Returns the explicit net-level meander constraint of this net, or null if unconstrained
   * directly at the net level.
   *
   * @return the explicit constraint, or null
   */
  public NetMeanderConstraint getExplicitMeanderConstraint() {
    return this.meanderConstraint;
  }

  /** Returns the pins and conduction areas of this net. */
  public Collection<Item> getTerminalItems() {
    Collection<Item> result = new LinkedList<>();
    BasicBoard board = this.netList.getBoard();
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof Connectable) {
        if (currentItem.containsNet(this.netNumber) && !currentItem.isRoutable()) {
          result.add(currentItem);
        }
      }
    }
    return result;
  }

  /** Returns the pins of this net. */
  public Collection<Pin> getPins() {
    Collection<Pin> result = new LinkedList<>();
    BasicBoard board = this.netList.getBoard();
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof Pin pin) {
        if (currentItem.containsNet(this.netNumber)) {
          result.add(pin);
        }
      }
    }
    return result;
  }

  /** Returns all items of this net. */
  public Collection<Item> getItems() {
    Collection<Item> result = new LinkedList<>();
    BasicBoard board = this.netList.getBoard();
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem.containsNet(this.netNumber)) {
        result.add(currentItem);
      }
    }
    return result;
  }

  /** Returns the cumulative trace length of all traces on the board belonging to this net. */
  public double getTraceLength() {
    double cumulativeTraceLength = 0;
    Collection<Item> netItems = netList.getBoard().getConnectableItems(this.netNumber);
    for (Item currentItem : netItems) {

      if (currentItem instanceof Trace trace) {
        cumulativeTraceLength += trace.getLength();
      }
    }
    return cumulativeTraceLength;
  }

  /**
   * Returns the total vertical via barrel length in internal board units for all vias on this net,
   * using {@link app.freerouting.board.model.structure.LayerStructure#viaLengthMm(int, int)} when
   * layer Z positions are present and falling back to {@link BoardRules#getEffectiveViaLength()}
   * otherwise.
   */
  static double viaVerticalLengthBoardUnits(Via via, BasicBoard board, double fallbackBoardUnits) {
    double spanMm =
        (board.layerStructure != null)
            ? board.layerStructure.viaLengthMm(via.firstLayer(), via.lastLayer())
            : 0.0;
    if (spanMm > 0.0) {
      return PhysicalLengthUnits.mmToBoard(spanMm, board.communication);
    }
    return Math.max(0.0, fallbackBoardUnits);
  }

  private static Double itemDelayPs(
      Item currentItem,
      BasicBoard board,
      TuningProfile profile,
      double fallbackRate,
      double fallbackViaBoardUnits) {
    if (currentItem instanceof Trace trace) {
      int layerIdx = trace.getLayer();
      double ratePsPerCm = fallbackRate;
      if (profile != null
          && board.layerStructure != null
          && layerIdx >= 0
          && layerIdx < board.layerStructure.layers.length) {
        TrackPropagation tp =
            profile.getTrackPropagation(board.layerStructure.layers[layerIdx].name);
        if (tp != null && tp.timeLengthFactor() > 0.0) {
          ratePsPerCm = tp.timeLengthFactor();
        }
      }
      if (ratePsPerCm > 0.0) {
        double traceMm = PhysicalLengthUnits.boardToMm(trace.getLength(), board.communication);
        return PhysicalLengthUnits.mmToPs(traceMm, ratePsPerCm);
      }
    } else if (currentItem instanceof Via via && profile != null) {
      int fromLayer = via.firstLayer();
      int toLayer = via.lastLayer();
      ViaDelayOverride override = null;
      if (!profile.viaDelayOverrides().isEmpty()
          && board.layerStructure != null
          && fromLayer >= 0
          && toLayer >= 0
          && fromLayer < board.layerStructure.layers.length
          && toLayer < board.layerStructure.layers.length) {
        override =
            profile.getViaDelayOverride(
                board.layerStructure.layers[fromLayer].name,
                board.layerStructure.layers[toLayer].name);
      }
      if (override != null) {
        return override.delayPs();
      } else if (profile.globalViaUnitDelay() > 0.0) {
        double spanMm =
            (board.layerStructure != null)
                ? board.layerStructure.viaLengthMm(fromLayer, toLayer)
                : 0.0;
        if (spanMm <= 0.0 && fallbackViaBoardUnits > 0.0) {
          spanMm = PhysicalLengthUnits.boardToMm(fallbackViaBoardUnits, board.communication);
        }
        if (spanMm > 0.0) {
          return PhysicalLengthUnits.mmToPs(spanMm, profile.globalViaUnitDelay());
        }
      }
    }
    return null;
  }

  public double getViaVerticalLengthBoardUnits() {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    if (board == null) {
      return 0.0;
    }
    double fallbackBoardUnits = (board.rules != null) ? board.rules.getEffectiveViaLength() : 0.0;
    double viaLengthBoardUnits = 0.0;
    Collection<Item> netItems = board.getConnectableItems(this.netNumber);
    for (Item currentItem : netItems) {
      if (currentItem instanceof Via via) {
        viaLengthBoardUnits += viaVerticalLengthBoardUnits(via, board, fallbackBoardUnits);
      }
    }
    return viaLengthBoardUnits;
  }

  /**
   * Returns the effective length of this net (2D copper traces plus vertical via barrel Z-length)
   * in internal board coordinate units.
   */
  public double getEffectiveLengthBoardUnits() {
    return getTraceLength() + getViaVerticalLengthBoardUnits();
  }

  /**
   * Returns the effective length of this net (2D copper traces plus vertical via barrel Z-length)
   * in millimeters.
   */
  public double getEffectiveLengthMm() {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    return PhysicalLengthUnits.boardToMm(
        getEffectiveLengthBoardUnits(), board != null ? board.communication : null);
  }

  /**
   * Returns the effective length of this net (2D copper traces plus vertical via barrel Z-length)
   * in physical nanometers.
   */
  public long getEffectiveLengthNm() {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    return PhysicalLengthUnits.boardToNm(
        getEffectiveLengthBoardUnits(), board != null ? board.communication : null);
  }

  /**
   * Returns the estimated signal propagation delay of this net in picoseconds using its net-class
   * {@link TuningProfile}, or {@code null} if no tuning profile or propagation velocity is
   * configured.
   */
  public Double getEffectiveDelayPs() {
    return getEffectiveDelayPs(null);
  }

  /**
   * Returns the estimated signal propagation delay of this net in picoseconds using its net-class
   * {@link TuningProfile} and an optional fallback {@code defaultPsPerCm} for layers without an
   * explicit {@link TrackPropagation} entry, or {@code null} if no velocity model applies.
   */
  public Double getEffectiveDelayPs(Double defaultPsPerCm) {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    if (board == null || board.rules == null) {
      return null;
    }
    TuningProfile profile =
        (this.netClass != null) ? this.netClass.getTuningProfile(board.rules) : null;
    double fallbackRate =
        (defaultPsPerCm != null && Double.isFinite(defaultPsPerCm) && defaultPsPerCm > 0.0)
            ? defaultPsPerCm
            : 0.0;
    if (profile == null && fallbackRate <= 0.0) {
      return null;
    }

    double totalPs = 0.0;
    boolean hasVelocityModel = fallbackRate > 0.0;
    double fallbackViaBoardUnits = board.rules.getEffectiveViaLength();
    Collection<Item> netItems = board.getConnectableItems(this.netNumber);
    for (Item currentItem : netItems) {
      Double delay = itemDelayPs(currentItem, board, profile, fallbackRate, fallbackViaBoardUnits);
      if (delay != null) {
        hasVelocityModel = true;
        totalPs += delay;
      } else if (currentItem instanceof Trace || currentItem instanceof Via) {
        // Any trace or via lacking a propagation delay model makes total delay unevaluable.
        return null;
      }
    }
    return hasVelocityModel ? totalPs : null;
  }

  /**
   * Returns the effective length across all subnets sharing {@link #name} in internal board units,
   * useful for multi-subnet ({@code fromto}/{@code order}) logical net totals. Shared physical
   * items carrying multiple subnet numbers are counted only once.
   */
  public double getLogicalEffectiveLengthBoardUnits() {
    if (this.netList == null) {
      return getEffectiveLengthBoardUnits();
    }
    Collection<Net> subnets = this.netList.get(this.name);
    if (subnets.size() <= 1) {
      return getEffectiveLengthBoardUnits();
    }
    BasicBoard board = this.netList.getBoard();
    if (board == null) {
      return 0.0;
    }
    double fallbackBoardUnits = (board.rules != null) ? board.rules.getEffectiveViaLength() : 0.0;
    Set<Item> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    double total = 0.0;
    for (Net subnet : subnets) {
      for (Item currentItem : board.getConnectableItems(subnet.netNumber)) {
        if (!seen.add(currentItem)) {
          continue;
        }
        if (currentItem instanceof Trace trace) {
          total += trace.getLength();
        } else if (currentItem instanceof Via via) {
          total += viaVerticalLengthBoardUnits(via, board, fallbackBoardUnits);
        }
      }
    }
    return total;
  }

  /**
   * Returns the effective length across all subnets sharing {@link #name} in physical nanometers.
   */
  public long getLogicalEffectiveLengthNm() {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    return PhysicalLengthUnits.boardToNm(
        getLogicalEffectiveLengthBoardUnits(), board != null ? board.communication : null);
  }

  /**
   * Returns the longest routed pin-to-pin (xSignal) copper path length on this logical net in
   * internal board units, including vertical via barrel lengths.
   */
  public double getLongestPinToPinLengthBoardUnits() {
    return NetPathLengthAnalyzer.maxPinToPinLengthBoardUnits(this);
  }

  /**
   * Returns the longest routed pin-to-pin (xSignal) copper path length on this logical net in
   * millimeters, including vertical via barrel lengths.
   */
  public double getLongestPinToPinLengthMm() {
    BasicBoard board = (this.netList != null) ? this.netList.getBoard() : null;
    return PhysicalLengthUnits.boardToMm(
        getLongestPinToPinLengthBoardUnits(), board != null ? board.communication : null);
  }

  /**
   * Returns the effective propagation delay across all subnets sharing {@link #name} in
   * picoseconds, or {@code null} if any subnet lacks a tuning profile / propagation velocity.
   * Shared physical items carrying multiple subnet numbers are counted only once.
   */
  public Double getLogicalEffectiveDelayPs() {
    if (this.netList == null) {
      return getEffectiveDelayPs();
    }
    Collection<Net> subnets = this.netList.get(this.name);
    if (subnets.size() <= 1) {
      return getEffectiveDelayPs();
    }
    BasicBoard board = this.netList.getBoard();
    if (board == null || board.rules == null) {
      return null;
    }
    double fallbackViaBoardUnits = board.rules.getEffectiveViaLength();
    Set<Item> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    double total = 0.0;
    for (Net subnet : subnets) {
      TuningProfile profile =
          (subnet.netClass != null) ? subnet.netClass.getTuningProfile(board.rules) : null;
      if (profile == null) {
        return null;
      }
      boolean subnetHasVelocityModel = false;
      for (Item currentItem : board.getConnectableItems(subnet.netNumber)) {
        Double delay = itemDelayPs(currentItem, board, profile, 0.0, fallbackViaBoardUnits);
        if (delay != null) {
          subnetHasVelocityModel = true;
          if (seen.add(currentItem)) {
            total += delay;
          }
        } else if (currentItem instanceof Trace || currentItem instanceof Via) {
          return null;
        }
      }
      if (!subnetHasVelocityModel) {
        return null;
      }
    }
    return total;
  }

  /** Returns the count of vias on the board belonging to this net. */
  public int getViaCount() {
    int result = 0;
    Collection<Item> netItems = netList.getBoard().getConnectableItems(this.netNumber);
    for (Item currentItem : netItems) {
      if (currentItem instanceof Via) {
        ++result;
      }
    }
    return result;
  }

  /** Sets whether this net contains a power plane. */
  public void setContainsPlane(boolean value) {
    containsPlane = value;
  }

  /**
   * Indicates, if this net contains a power plane. Used by the autorouter for setting the via costs
   * to the cheap plane via costs. May also be true, if a layer covered with a conductionArea of
   * this net is a signal layer.
   */
  public boolean containsPlane() {
    return containsPlane;
  }

  @Override
  public void printInfo(ItemInfoPrinter printer, Locale locale) {
    int viaCount = this.getViaCount();
    double cumulativeTraceLength = this.getTraceLength();
    Collection<Item> terminalItems = this.getTerminalItems();
    Collection<Printable> terminals = new LinkedList<>(terminalItems);
    int terminalItemCount = terminals.size();

    TextManager tm = new TextManager(this.getClass(), locale);

    printer.appendBold(tm.getText("net") + " ");
    printer.appendBold(this.name);
    printer.appendBold(": ");
    printer.append(tm.getText("class") + " ");
    printer.append(netClass.getName(), tm.getText("netClass"), netClass);
    printer.append(", ");
    printer.appendObjects(
        String.valueOf(terminalItemCount), tm.getText("terminal_items_2"), terminals);
    printer.append(" " + tm.getText("terminalItems"));
    printer.append(", " + tm.getText("viaCount") + " ");
    printer.append(String.valueOf(viaCount));
    printer.append(", " + tm.getText("traceLength") + " ");
    printer.append(cumulativeTraceLength);
    printer.newline();
  }
}
