package app.freerouting.drc;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.constants.Constants;
import app.freerouting.core.library.Package;
import app.freerouting.geometry.planar.Point;
import app.freerouting.io.kicad.KiCadDrcPosition;
import app.freerouting.io.kicad.KiCadDrcReport;
import app.freerouting.io.kicad.KiCadDrcViolation;
import app.freerouting.io.kicad.KiCadDrcViolationItem;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.util.gson.GsonProvider;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Design Rules Checker that centralizes DRC functionality. This class is responsible for detecting
 * clearance violations and other design rule issues.
 */
public class DesignRulesChecker {

  private final BasicBoard board;
  private final DesignRulesCheckerSettings drcSettings;
  public int maxConnections;
  // State for incomplete connections (ratsnest)
  private NetIncompletes[] netIncompletes;

  /**
   * Creates a design rules checker for the given board and settings.
   *
   * @param board the board to inspect
   * @param drcSettings checker configuration
   */
  public DesignRulesChecker(BasicBoard board, DesignRulesCheckerSettings drcSettings) {
    this.board = board;
    this.drcSettings = drcSettings;
  }

  /**
   * Collects all clearance violations on the board.
   *
   * @return Collection of all clearance violations found
   */
  public Collection<ClearanceViolation> getAllClearanceViolations() {
    List<ClearanceViolation> allViolations = new ArrayList<>();
    java.util.Set<String> seenViolations = new java.util.HashSet<>();

    // Iterate through all items on the board
    Collection<Item> items = board.getItems();
    for (Item item : items) {
      if (item != null) {
        // Get clearance violations for this item
        Collection<ClearanceViolation> itemViolations = item.clearanceViolations();

        // Deduplicate violations - A-B and B-A are the same violation
        for (ClearanceViolation violation : itemViolations) {
          int id1 = violation.firstItem.getId();
          int id2 = violation.secondItem.getId();

          // Create a unique key using sorted IDs to avoid duplicates
          String key =
              (id1 < id2
                      ? id1 + "-" + id2 + "-" + violation.layer
                      : id2 + "-" + id1 + "-" + violation.layer)
                  + (violation.holeToHole ? "-h" : "");

          if (!seenViolations.contains(key)) {
            seenViolations.add(key);
            allViolations.add(violation);
          }
        }
      }
    }

    return allViolations;
  }

  /**
   * Collects all unconnected items on the board.
   *
   * @return Collection of all unconnected items found
   */
  public Collection<UnconnectedItems> getAllUnconnectedItems() {
    List<UnconnectedItems> unconnectedItems = new ArrayList<>();

    // Group items by net
    java.util.Map<Integer, List<Item>> itemsByNet = new java.util.HashMap<>();
    for (Item item : board.getItems()) {
      if (item instanceof app.freerouting.board.model.items.Connectable && item.netCount() > 0) {
        int netNumber = item.getNetNumber(0);
        itemsByNet.computeIfAbsent(netNumber, k -> new ArrayList<>()).add(item);
      }
    }

    // For each net, find truly unconnected items
    for (java.util.Map.Entry<Integer, List<Item>> entry : itemsByNet.entrySet()) {
      int netNumber = entry.getKey();
      List<Item> netItems = entry.getValue();

      if (netItems.size() <= 1) {
        continue; // Single item nets are not unconnected
      }

      // Get all connected sets for this net
      java.util.List<java.util.Set<Item>> connectedSets = new java.util.ArrayList<>();
      java.util.Set<Item> processedItems = new java.util.HashSet<>();

      for (Item item : netItems) {
        if (processedItems.contains(item)) {
          continue;
        }

        // Get the connected set for this item
        Collection<Item> connectedSet = item.getConnectedSet(netNumber);
        java.util.Set<Item> setItems = new java.util.HashSet<>(connectedSet);

        // Only add items that are actually in this net
        setItems.retainAll(netItems);

        if (!setItems.isEmpty()) {
          connectedSets.add(setItems);
          processedItems.addAll(setItems);
        }
      }

      // If there are multiple connected sets, we have unconnected items
      // Report only ONE entry per net, but include items from the disconnected groups
      if (connectedSets.size() >= 2) {
        // Find representative items from the first two sets
        Item item1 = findRepresentativeItem(connectedSets.get(0));
        Item item2 = findRepresentativeItem(connectedSets.get(1));

        if (item1 != null && item2 != null) {
          // Include only items from the two disconnected groups for investigation
          List<Item> unconnectedGroupItems = new ArrayList<>();
          unconnectedGroupItems.addAll(connectedSets.get(0));
          unconnectedGroupItems.addAll(connectedSets.get(1));
          unconnectedItems.add(new UnconnectedItems(item1, item2, unconnectedGroupItems));
        }
      }
    }

    // Check for dangling traces - traces with unconnected ends
    for (Item item : board.getItems()) {
      if (item instanceof Trace trace) {
        Collection<Item> startContacts = trace.getStartContacts();
        Collection<Item> endContacts = trace.getEndContacts();

        // A trace is dangling if either its start or end has no contacts
        if (startContacts.isEmpty() || endContacts.isEmpty()) {
          // Only add if not already in the list
          if (!unconnectedItems.stream().anyMatch(ui -> ui.firstItem == trace)) {
            unconnectedItems.add(new UnconnectedItems(trace, null, "track_dangling"));
          }
        }
      }
    }

    // Check for dangling vias - vias not connected or connected on only one layer
    for (Item item : board.getItems()) {
      if (item instanceof Via via) {
        // Use the isTail() method which checks if via has contacts on at most 1 layer
        if (via.isTail()) {
          unconnectedItems.add(new UnconnectedItems(via, null, "via_dangling"));
        }
      }
    }

    return unconnectedItems;
  }

  /**
   * Checks for copper pour (conduction area) fragmentation, detecting isolated copper islands where
   * pins or vias are severed from the net's primary connected set, or dead floating copper islands.
   *
   * @return Collection of detected zone island violations
   */
  public Collection<ZoneIslandViolation> getZoneIslandViolations() {
    List<ZoneIslandViolation> violations = new ArrayList<>();
    Collection<ConductionArea> conductionAreas = board.getConductionAreas();
    if (conductionAreas == null || conductionAreas.isEmpty()) {
      return violations;
    }

    double minDeadCopperArea =
        1.0
            * board.communication.getResolution(Unit.MM)
            * board.communication.getResolution(Unit.MM);

    for (ConductionArea ca : conductionAreas) {
      app.freerouting.geometry.planar.PlanarArea detailedFill = ca.getDetailedFillArea();
      if (detailedFill == null || detailedFill.isEmpty()) {
        continue;
      }

      List<app.freerouting.geometry.planar.PlanarArea> islands =
          detailedFill.decomposeIntoIslands();
      if (islands.size() <= 1) {
        continue; // Single continuous pour, no fragmentation
      }

      int netNumber = ca.netCount() > 0 ? ca.getNetNumber(0) : 0;
      int layer = ca.getLayer();

      // Find all connectable items belonging to this net on this layer
      List<Item> sameNetItemsOnLayer = new ArrayList<>();
      for (Item item : board.getItems()) {
        if (item != ca
            && item instanceof app.freerouting.board.model.items.Connectable
            && item.sharesNet(ca)
            && item.sharesLayer(ca)) {
          sameNetItemsOnLayer.add(item);
        }
      }

      // Map items to each island
      List<List<Item>> islandItems = new ArrayList<>(islands.size());
      for (app.freerouting.geometry.planar.PlanarArea island : islands) {
        List<Item> contained = new ArrayList<>();
        for (Item item : sameNetItemsOnLayer) {
          Point center = null;
          if (item instanceof app.freerouting.board.model.items.DrillItem drillItem) {
            center = drillItem.getCenter();
          } else if (item instanceof Trace trace) {
            center = trace.firstCorner();
          }
          if (center != null) {
            app.freerouting.geometry.planar.FloatPoint fp = center.toFloat();
            if (island.contains(fp.x, fp.y)) {
              contained.add(item);
            }
          }
        }
        islandItems.add(contained);
      }

      // Determine which island is the primary (has the most connected items or connects to the main
      // set)
      int primaryIndex = -1;
      int maxConnectedItems = -1;
      for (int i = 0; i < islands.size(); i++) {
        int count = islandItems.get(i).size();
        if (count > maxConnectedItems) {
          maxConnectedItems = count;
          primaryIndex = i;
        }
      }

      // Check each island against the primary
      for (int i = 0; i < islands.size(); i++) {
        app.freerouting.geometry.planar.PlanarArea island = islands.get(i);
        List<Item> items = islandItems.get(i);

        if (!items.isEmpty()) {
          if (i != primaryIndex) {
            // Check if any item in this island can reach the items in the primary island through
            // traces/vias elsewhere on the board
            boolean connectedToPrimary = false;
            if (primaryIndex >= 0 && !islandItems.get(primaryIndex).isEmpty()) {
              Item repItemInPrimary = islandItems.get(primaryIndex).get(0);
              Collection<Item> connectedSet = repItemInPrimary.getConnectedSet(netNumber, true);
              for (Item item : items) {
                if (connectedSet.contains(item)) {
                  connectedToPrimary = true;
                  break;
                }
              }
            }

            if (!connectedToPrimary) {
              violations.add(
                  new ZoneIslandViolation(
                      ca, island, layer, netNumber, "isolated_island_unconnected", items));
            }
          }
        } else {
          // Island with zero contact items: check if it exceeds minimum dead copper threshold
          double approxArea = island.getArea();
          if (approxArea >= minDeadCopperArea) {
            violations.add(
                new ZoneIslandViolation(
                    ca,
                    island,
                    layer,
                    netNumber,
                    "isolated_island_dead_copper",
                    Collections.emptyList()));
          }
        }
      }
    }

    return violations;
  }

  /**
   * Finds a representative item from a connected set, preferring Pins over other items.
   *
   * @param connectedSet The set of connected items
   * @return A representative item, or null if the set is empty
   */
  private Item findRepresentativeItem(java.util.Set<Item> connectedSet) {
    // Prefer Pins
    for (Item item : connectedSet) {
      if (item instanceof Pin) {
        return item;
      }
    }
    // Then Traces
    for (Item item : connectedSet) {
      if (item instanceof Trace) {
        return item;
      }
    }
    // Finally any item
    return connectedSet.isEmpty() ? null : connectedSet.iterator().next();
  }

  /**
   * Generates a DRC report in KiCad JSON format.
   *
   * @param sourceFile Name of the source file
   * @param coordinateUnit Unit for coordinates (e.g., "mm", "mil")
   * @return DRC report in KiCad JSON format
   */
  public KiCadDrcReport generateReport(String sourceFile, String coordinateUnit) {
    KiCadDrcReport report =
        new KiCadDrcReport(
            coordinateUnit, sourceFile, "Freerouting " + Constants.FREEROUTING_VERSION);

    // Get all clearance violations
    Collection<ClearanceViolation> violations = getAllClearanceViolations();

    FRLogger.trace(
        "DesignRulesChecker.generateReport",
        "drc_check_started",
        "DRC check started: total_clearance_violations="
            + violations.size()
            + ", coordinate_unit="
            + coordinateUnit
            + ", source_file="
            + sourceFile,
        "DRC Check",
        new Point[0]);

    // Convert internal violations to DRC report format
    for (ClearanceViolation violation : violations) {
      KiCadDrcViolation kiCadDrcViolation = convertToDrcViolation(violation, coordinateUnit);
      report.addViolation(kiCadDrcViolation);

      FRLogger.trace(
          "DesignRulesChecker.generateReport",
          "drc_violation",
          "DRC violation: type=clearance"
              + ", item1="
              + violation.firstItem.toString()
              + ", item2="
              + violation.secondItem.toString()
              + ", layer="
              + violation.layer
              + ", expected="
              + (violation.expectedClearance / 10000.0)
              + "mm"
              + ", actual="
              + (violation.actualClearance / 10000.0)
              + "mm"
              + ", delta="
              + ((violation.expectedClearance - violation.actualClearance) / 10000.0)
              + "mm",
          "DRC Check",
          new Point[] {violation.shape.centreOfGravity().round()});
    }

    // Get all unconnected items
    Collection<UnconnectedItems> unconnectedItems = getAllUnconnectedItems();

    FRLogger.trace(
        "DesignRulesChecker.generateReport",
        "unconnectedItems",
        "Unconnected items found: count=" + unconnectedItems.size(),
        "DRC Check",
        new Point[0]);

    // Convert unconnected items to DRC report format
    for (UnconnectedItems unconnectedItem : unconnectedItems) {
      KiCadDrcViolation kiCadDrcViolation = convertToDrcViolation(unconnectedItem, coordinateUnit);
      if ("track_dangling".equals(unconnectedItem.type)
          || "via_dangling".equals(unconnectedItem.type)) {
        report.addViolation(kiCadDrcViolation);
      } else {
        report.addUnconnectedItem(kiCadDrcViolation);
      }
    }

    // Get all zone island violations
    Collection<ZoneIslandViolation> zoneViolations = getZoneIslandViolations();
    for (ZoneIslandViolation zv : zoneViolations) {
      KiCadDrcViolation kiCadDrcViolation = convertToDrcViolation(zv, coordinateUnit);
      if ("isolated_island_unconnected".equals(zv.type)) {
        report.addUnconnectedItem(kiCadDrcViolation);
      } else {
        report.addViolation(kiCadDrcViolation);
      }
    }

    // Get length and differential-pair skew violations (using via-Z effective length)
    for (NetLengthViolation lv : getAllLengthViolations()) {
      report.addViolation(convertToDrcViolation(lv));
    }
    for (DiffPairSkewViolation sv : getAllDiffPairSkewViolations()) {
      report.addViolation(convertToDrcViolation(sv));
    }
    for (DiffPairCouplingViolation cv : getAllDiffPairCouplingViolations()) {
      report.addViolation(convertToDrcViolation(cv));
    }
    for (MatchedGroupViolation gv : getAllMatchedGroupViolations()) {
      report.addViolation(convertToDrcViolation(gv));
    }

    FRLogger.trace(
        "DesignRulesChecker.generateReport",
        "drc_check_completed",
        "DRC check completed: total_violations="
            + report.violations.size()
            + ", total_unconnected="
            + report.unconnectedItems.size()
            + ", total_zone_islands="
            + zoneViolations.size(),
        "DRC Check",
        new Point[0]);

    return report;
  }

  /**
   * Converts an internal ClearanceViolation to a DrcViolation for the report.
   *
   * @param violation Internal clearance violation
   * @param coordinateUnit Unit for coordinates
   * @return DRC violation in report format
   */
  private KiCadDrcViolation convertToDrcViolation(
      ClearanceViolation violation, String coordinateUnit) {
    List<KiCadDrcViolationItem> items = new ArrayList<>();

    // Create items for first and second objects
    String firstItemDesc = getItemDescription(violation.firstItem);
    String secondItemDesc = getItemDescription(violation.secondItem);

    // Position is the center of gravity of the violation shape
    var firstItemCenterOfGravity = violation.firstItem.boundingBox().centreOfGravity();
    KiCadDrcPosition firstItemPos =
        new KiCadDrcPosition(
            convertCoordinate(firstItemCenterOfGravity.x, coordinateUnit),
            convertCoordinate(firstItemCenterOfGravity.y, coordinateUnit));
    var secondItemCenterOfGravity = violation.secondItem.boundingBox().centreOfGravity();
    KiCadDrcPosition secondItemPos =
        new KiCadDrcPosition(
            convertCoordinate(secondItemCenterOfGravity.x, coordinateUnit),
            convertCoordinate(secondItemCenterOfGravity.y, coordinateUnit));

    // Use item IDs as UUIDs (they are unique within the board)
    String firstUuid = String.valueOf(violation.firstItem.getId());
    String secondUuid = String.valueOf(violation.secondItem.getId());

    items.add(new KiCadDrcViolationItem(firstItemDesc, firstItemPos, firstUuid));
    items.add(new KiCadDrcViolationItem(secondItemDesc, secondItemPos, secondUuid));

    // Determine violation type
    String type = "clearance";
    if (violation.holeToHole) {
      type = "hole_to_hole";
    } else if (isHole(violation.firstItem) || isHole(violation.secondItem)) {
      type = "holeClearance";
    }

    // Create violation description
    String description;
    if ("hole_to_hole".equals(type)) {
      description =
          "Drilled holes too close together: %s and %s (expected: %.4f %s, actual: %.4f %s)"
              .formatted(
                  firstItemDesc,
                  secondItemDesc,
                  convertCoordinate(violation.expectedClearance, coordinateUnit),
                  coordinateUnit,
                  convertCoordinate(violation.actualClearance, coordinateUnit),
                  coordinateUnit);
    } else if ("holeClearance".equals(type)) {
      description =
          "Hole clearance violation between %s and %s (expected: %.4f %s, actual: %.4f %s)"
              .formatted(
                  firstItemDesc,
                  secondItemDesc,
                  convertCoordinate(violation.expectedClearance, coordinateUnit),
                  coordinateUnit,
                  convertCoordinate(violation.actualClearance, coordinateUnit),
                  coordinateUnit);
    } else {
      description =
          "Clearance violation between %s and %s (expected: %.4f %s, actual: %.4f %s)"
              .formatted(
                  firstItemDesc,
                  secondItemDesc,
                  convertCoordinate(violation.expectedClearance, coordinateUnit),
                  coordinateUnit,
                  convertCoordinate(violation.actualClearance, coordinateUnit),
                  coordinateUnit);
    }

    return new KiCadDrcViolation(type, description, "error", items);
  }

  private KiCadDrcViolation convertToDrcViolation(
      UnconnectedItems unconnectedItems, String coordinateUnit) {
    List<KiCadDrcViolationItem> items = new ArrayList<>();

    String description;

    if ("track_dangling".equals(unconnectedItems.type)
        || "via_dangling".equals(unconnectedItems.type)) {
      // For dangling items, show only the single item
      Item item = unconnectedItems.firstItem;

      String itemDesc;
      if ("via_dangling".equals(unconnectedItems.type)) {
        itemDesc = getItemDescription(item);
      } else {
        // Get detailed track description with layer and length
        itemDesc = getDetailedTraceDescription(item, coordinateUnit);
      }

      var itemCenterOfGravity = item.boundingBox().centreOfGravity();
      KiCadDrcPosition itemPos =
          new KiCadDrcPosition(
              convertCoordinate(itemCenterOfGravity.x, coordinateUnit),
              convertCoordinate(itemCenterOfGravity.y, coordinateUnit));

      String uuid = String.valueOf(item.getId());
      items.add(new KiCadDrcViolationItem(itemDesc, itemPos, uuid));

      description =
          switch (unconnectedItems.type) {
            case "via_dangling" -> "Via is not connected or connected on only one layer";
            case "track_dangling" -> "Track has unconnected end";
            default -> "Unconnected item: " + itemDesc;
          };

      return new KiCadDrcViolation(unconnectedItems.type, description, "warning", items);
    }

    // Create items for all items from the unconnected net
    // This provides better visibility of all affected components/pins
    for (Item item : unconnectedItems.allItems) {
      String itemDesc = getItemDescription(item);
      var itemCenterOfGravity = item.boundingBox().centreOfGravity();
      KiCadDrcPosition itemPos =
          new KiCadDrcPosition(
              convertCoordinate(itemCenterOfGravity.x, coordinateUnit),
              convertCoordinate(itemCenterOfGravity.y, coordinateUnit));
      String uuid = String.valueOf(item.getId());
      items.add(new KiCadDrcViolationItem(itemDesc, itemPos, uuid));
    }

    // Create violation description using the first two representative items
    String fromItemDesc = getItemDescription(unconnectedItems.firstItem);
    if (unconnectedItems.secondItem != null) {
      String toItemDesc = getItemDescription(unconnectedItems.secondItem);
      description =
          "Unconnected items: %s and %s (%d total items in net)"
              .formatted(fromItemDesc, toItemDesc, unconnectedItems.allItems.size());
    } else {
      description = "Unconnected item: %s".formatted(fromItemDesc);
    }

    return new KiCadDrcViolation(unconnectedItems.type, description, "warning", items);
  }

  private KiCadDrcViolation convertToDrcViolation(
      ZoneIslandViolation zoneViolation, String coordinateUnit) {
    List<KiCadDrcViolationItem> items = new ArrayList<>();

    double[] center = zoneViolation.getCenter();
    KiCadDrcPosition pos =
        new KiCadDrcPosition(
            convertCoordinate(center[0], coordinateUnit),
            convertCoordinate(center[1], coordinateUnit));

    String caDesc = getItemDescription(zoneViolation.conductionArea);
    String caUuid = String.valueOf(zoneViolation.conductionArea.getId());
    items.add(new KiCadDrcViolationItem(caDesc, pos, caUuid));

    for (Item item : zoneViolation.itemsInIsland) {
      String itemDesc = getItemDescription(item);
      var itemCenter = item.boundingBox().centreOfGravity();
      KiCadDrcPosition itemPos =
          new KiCadDrcPosition(
              convertCoordinate(itemCenter.x, coordinateUnit),
              convertCoordinate(itemCenter.y, coordinateUnit));
      String uuid = String.valueOf(item.getId());
      items.add(new KiCadDrcViolationItem(itemDesc, itemPos, uuid));
    }

    String netName = "unknown";
    if (zoneViolation.netNumber > 0) {
      Net net = board.rules.nets.get(zoneViolation.netNumber);
      if (net != null) {
        netName = net.name;
      }
    }

    String description;
    if ("isolated_island_dead_copper".equals(zoneViolation.type)) {
      description =
          "Isolated copper island without electrical connection on net ["
              + netName
              + "] (Conduction Area #"
              + zoneViolation.conductionArea.getId()
              + ")";
    } else {
      description =
          "Isolated copper island on net ["
              + netName
              + "] containing "
              + zoneViolation.itemsInIsland.size()
              + " disconnected item(s) from Conduction Area #"
              + zoneViolation.conductionArea.getId();
    }

    String severity =
        "isolated_island_unconnected".equals(zoneViolation.type) ? "error" : "warning";
    return new KiCadDrcViolation(zoneViolation.type, description, severity, items);
  }

  private boolean isHole(Item item) {
    if (item instanceof Via) {
      return true;
    }
    // Pins are treated as holes for DRC classification to match expected output,
    // although this might include SMT pins (DrillItem).
    return item instanceof Pin;
  }

  /**
   * Gets a human-readable description of an item.
   *
   * @param item The item to describe
   * @return Description string
   */
  private String getItemDescription(Item item) {
    StringBuilder desc = new StringBuilder();

    if (item instanceof Trace) {
      desc.append("Trace");
    } else if (item instanceof Via) {
      desc.append("Via");
    } else if (item instanceof Pin) {
      desc.append("Pin");
    } else if (item instanceof ConductionArea) {
      desc.append("Conduction Area");
    } else {
      desc.append(item.getClass().getSimpleName());
    }

    // Add net information
    if (item.netCount() > 0) {
      String netName = board.rules.nets.get(item.getNetNumber(0)).name;
      desc.append(" [").append(netName).append("]");
    }

    return desc.toString();
  }

  /**
   * Gets a detailed description of a trace including net, layer, and length.
   *
   * @param item The trace item to describe
   * @param coordinateUnit Unit for coordinates
   * @return Detailed description string
   */
  private String getDetailedTraceDescription(Item item, String coordinateUnit) {
    StringBuilder desc = new StringBuilder("Track");

    // Add net information
    if (item.netCount() > 0) {
      String netName = board.rules.nets.get(item.getNetNumber(0)).name;
      desc.append(" [").append(netName).append("]");
    }

    // Add layer information
    if (item instanceof Trace trace) {
      int layer = trace.getLayer();
      String layerName = board.layerStructure.layers[layer].name;
      desc.append(" on ").append(layerName);

      // Add length information
      double lengthInBoardUnits = trace.getLength();
      double lengthInTargetUnits = convertCoordinate(lengthInBoardUnits, coordinateUnit);
      desc.append(", length ")
          .append(String.format("%.4f", lengthInTargetUnits))
          .append(" ")
          .append(coordinateUnit);
    }

    return desc.toString();
  }

  /**
   * Converts a coordinate value from board's internal coordinate system to the specified unit.
   *
   * @param boardCoordinate Coordinate in board's internal system
   * @param coordinateUnit Target unit ("mm", "mil", etc.)
   * @return Coordinate value in the target unit
   */
  private double convertCoordinate(double boardCoordinate, String coordinateUnit) {
    // First, convert from board's internal coordinate system to DSN coordinates (in
    // the board's unit)
    double dsnCoordinate = board.communication.coordinateTransform.boardToDsn(boardCoordinate);

    // Get the board's native unit
    Unit boardUnit = board.communication.unit;

    // Determine target unit
    Unit targetUnit;
    if ("mm".equals(coordinateUnit)) {
      targetUnit = Unit.MM;
    } else if ("mil".equals(coordinateUnit)) {
      targetUnit = Unit.MIL;
    } else if ("inch".equals(coordinateUnit)) {
      targetUnit = Unit.INCH;
    } else if ("um".equals(coordinateUnit)) {
      targetUnit = Unit.UM;
    } else {
      // Default to board unit if unknown
      targetUnit = boardUnit;
    }

    // If the target unit is different from the board unit, convert
    if (targetUnit != boardUnit) {
      return Unit.scale(dsnCoordinate, boardUnit, targetUnit);
    }

    return dsnCoordinate;
  }

  /**
   * Initializes the incomplete connection calculations for all nets on the board. Incomplete
   * connections (airlines) are determined based on the items associated with each net. This is not
   * equivalent to the total number of connections, as some nets may have multiple items already
   * connected together. This is also not equivalent to the number of not-completed nets, as a net
   * may have multiple connections with some connections completed while others remain incomplete.
   */
  public void calculateAllIncompletes() {
    int maxNetNo = board.rules.nets.maxNetNumber();
    // Create the net item lists at once for performance reasons.
    java.util.Vector<Collection<Item>> netItemLists = new java.util.Vector<>(maxNetNo);
    for (int i = 0; i < maxNetNo; i++) {
      netItemLists.add(new java.util.LinkedList<>());
    }
    java.util.Iterator<app.freerouting.datastructures.UndoableObjects.UndoableObjectNode> it =
        board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof app.freerouting.board.model.items.Connectable) {
        for (int i = 0; i < currentItem.netCount(); i++) {
          netItemLists.get(currentItem.getNetNumber(i) - 1).add(currentItem);
        }
      }
    }
    // Correct formula: for each net with ≥2 items, (items - 1) connections are needed
    // (minimum spanning tree). Nets with 0 or 1 items contribute 0.
    // The old formula (total_items - netCount) incorrectly included empty nets in the
    // denominator, producing a maxConnections value that was too small and could even be
    // negative or zero, which caused getNormalizedScore() to always return 0.
    this.maxConnections =
        netItemLists.stream()
            .filter(list -> !list.isEmpty())
            .mapToInt(
                list -> {
                  long endpointCount =
                      list.stream()
                          .filter(item -> item instanceof Pin || item instanceof ConductionArea)
                          .count();
                  return (int) Math.max(0, endpointCount - 1);
                })
            .sum();

    int totalItems = netItemLists.stream().mapToInt(Collection::size).sum();
    FRLogger.trace(
        "DesignRulesChecker.calculateAllIncompletes",
        "maxConnections",
        "Calculated maxConnections="
            + this.maxConnections
            + ", total_items="
            + totalItems
            + ", netCount="
            + netItemLists.size()
            + " (formula: total_items - netCount)",
        "Incomplete Count",
        new Point[0]);

    int[] focusNets = new int[] {98, 99};
    for (int netNumber : focusNets) {
      if (netNumber >= 1 && netNumber <= netItemLists.size()) {
        int netItemsCount = netItemLists.get(netNumber - 1).size();
        Net net = board.rules.nets.get(netNumber);
        String netName = net != null ? net.name : "unknown";
        FRLogger.trace(
            "DesignRulesChecker.calculateAllIncompletes",
            "netItemCount",
            "Net item count: net=" + netNumber + ", name=" + netName + ", items=" + netItemsCount,
            "Net #" + netNumber + " (" + netName + ")",
            new Point[0]);

        // Let's validate all the polyline traces for this net
        var netItems = netItemLists.get(netNumber - 1);
        for (Item item : netItems) {
          if (item instanceof PolylineTrace trace) {
            // trace.validateAndLogPolylineIntegrity();
          }
        }
      }
    }

    this.netIncompletes = new NetIncompletes[maxNetNo];
    for (int i = 0; i < netIncompletes.length; i++) {
      // netNumber is 1-based, index is 0-based
      int netNumber = i + 1;
      netIncompletes[i] = new NetIncompletes(netNumber, netItemLists.get(i), board);
    }
  }

  /**
   * Recalculates the incomplete connections (airlines) for the specified net.
   *
   * @param netNumber The number of the net to recalculate.
   */
  public void recalculateNetIncompletes(int netNumber) {
    if (netIncompletes == null) {
      calculateAllIncompletes();
      return;
    }
    if (netNumber >= 1 && netNumber <= netIncompletes.length) {
      Collection<Item> itemList = board.getConnectableItems(netNumber);
      netIncompletes[netNumber - 1] = new NetIncompletes(netNumber, itemList, board);
    }
  }

  /**
   * Recalculates the incomplete connections for the specified net using a provided list of items.
   *
   * @param netNumber The number of the net to recalculate.
   * @param itemList The collection of items belonging to the net.
   */
  public void recalculateNetIncompletes(int netNumber, Collection<Item> itemList) {
    if (netIncompletes == null) {
      calculateAllIncompletes(); // Initialize if not already done, though this might be expensive
      // if we only
      // want one net. catch-22.
      // But effectively we need the array initialized.
    }
    if (netNumber >= 1 && netNumber <= netIncompletes.length) {
      // copy itemList, because it will be changed inside the constructor of
      // NetIncompletes
      Collection<Item> items = new java.util.LinkedList<>(itemList);
      netIncompletes[netNumber - 1] = new NetIncompletes(netNumber, items, board);
    }
  }

  /** Returns the total number of incomplete connections (airlines) across all nets. */
  public int getIncompleteCount() {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }

    int result = 0;
    StringBuilder detailsBuilder = new StringBuilder();
    int netsWithIncompletes = 0;

    for (int i = 0; i < netIncompletes.length; i++) {
      int count = this.netIncompletes[i].count();
      if (count > 0) {
        result += count;
        netsWithIncompletes++;
        if (netsWithIncompletes <= 10) { // Log first 10 nets with incompletes
          Net net = board.rules.nets.get(i + 1);
          String netName = net != null ? net.name : "unknown";
          detailsBuilder
              .append("Net #")
              .append(i + 1)
              .append(" (")
              .append(netName)
              .append("): ")
              .append(count)
              .append(" incomplete(s); ");
        }
      }
    }

    FRLogger.trace(
        "DesignRulesChecker.getIncompleteCount",
        "total_incompletes_calculated",
        "Total incomplete count: "
            + result
            + ", nets_with_incompletes="
            + netsWithIncompletes
            + ", first_few_nets="
            + detailsBuilder.toString(),
        "Incomplete Count",
        new Point[0]);

    return result;
  }

  /**
   * Returns the net numbers that still have at least one incomplete connection. Uses the incomplete
   * state already computed by {@link #calculateAllIncompletes()} or {@link #getIncompleteCount()}.
   */
  public Set<Integer> incompleteNetNumbers() {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    Set<Integer> result = new TreeSet<>();
    for (int i = 0; i < netIncompletes.length; i++) {
      if (this.netIncompletes[i].count() > 0) {
        result.add(i + 1);
      }
    }
    return result;
  }

  /** Returns the number of incomplete connections for a specific net. */
  public int getIncompleteCount(int netNumber) {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    if (netNumber <= 0 || netNumber > netIncompletes.length) {
      return 0;
    }

    int result = netIncompletes[netNumber - 1].count();
    Net net = board.rules.nets.get(netNumber);
    String netName = net != null ? net.name : "unknown";

    FRLogger.trace(
        "DesignRulesChecker.getIncompleteCount",
        "net_incomplete_count",
        "Net incomplete count: net="
            + netNumber
            + ", name="
            + netName
            + ", incompleteCount="
            + result,
        "Net #" + netNumber + " (" + netName + ")",
        new Point[0]);

    return result;
  }

  /**
   * Structured net effective-length violation (positive delta = over max, negative = under min).
   */
  public record NetLengthViolation(
      Net net, double effectiveLengthMm, double minLengthMm, double maxLengthMm, double deltaMm) {}

  /**
   * Structured differential-pair coupling violation (cross-layer split, spacing deviation, or
   * exceeded max uncoupled length).
   */
  public record DiffPairCouplingViolation(
      DifferentialPair pair,
      double maxUncoupledAllowedMm,
      double measuredUncoupledMm,
      double targetGapMm,
      double maxGapDeviationMm,
      boolean layerMismatch) {}

  public record DiffPairSkewViolation(
      DifferentialPair pair,
      double positiveLengthMm,
      double negativeLengthMm,
      double skewMm,
      double maxSkewMm,
      Double skewPs) {
    /** Backward-compatible constructor without time-domain skew. */
    public DiffPairSkewViolation(
        DifferentialPair pair,
        double positiveLengthMm,
        double negativeLengthMm,
        double skewMm,
        double maxSkewMm) {
      this(pair, positiveLengthMm, negativeLengthMm, skewMm, maxSkewMm, null);
    }
  }

  /** Structured matched-length group skew/phase violation. */
  public record MatchedGroupViolation(
      MatchedLengthGroup group,
      double maxDeltaMm,
      double allowedToleranceMm,
      Double maxDeltaPs,
      Double allowedTolerancePs) {}

  /** Returns all net effective-length violations using trace + via Z-length. */
  public List<NetLengthViolation> getAllLengthViolations() {
    if (board == null || board.rules == null || board.rules.nets == null) {
      return Collections.emptyList();
    }
    List<NetLengthViolation> violations = new ArrayList<>();
    int maxNetNo = board.rules.nets.maxNetNumber();
    for (int netNo = 1; netNo <= maxNetNo; netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null) {
        continue;
      }
      NetLengthConstraint constraint = net.getLengthConstraint();
      if (constraint == null || !constraint.isConstrained()) {
        continue;
      }
      double effectiveBoard = net.getEffectiveLengthBoardUnits();
      double minBoard = constraint.minLength();
      double maxBoard = constraint.maxLength();
      double deltaBoard = 0.0;
      if (maxBoard > 0.0 && effectiveBoard > maxBoard) {
        deltaBoard = effectiveBoard - maxBoard;
      } else if (minBoard > 0.0 && effectiveBoard < minBoard) {
        NetIncompletes inc = getNetIncompletes(netNo);
        boolean fullyRouted = inc != null && inc.incompletes.isEmpty();
        if (fullyRouted && (effectiveBoard > 0.0 || net.getTerminalItems().size() >= 2)) {
          deltaBoard = effectiveBoard - minBoard;
        }
      }
      if (Math.abs(deltaBoard) > 1e-3) {
        violations.add(
            new NetLengthViolation(
                net,
                PhysicalLengthUnits.boardToMm(effectiveBoard, board.communication),
                PhysicalLengthUnits.boardToMm(minBoard, board.communication),
                PhysicalLengthUnits.boardToMm(maxBoard, board.communication),
                PhysicalLengthUnits.boardToMm(deltaBoard, board.communication)));
      }
    }
    return violations;
  }

  /** Returns all differential-pair intra-pair skew violations using effective lengths/delays. */
  public List<DiffPairSkewViolation> getAllDiffPairSkewViolations() {
    return getAllDiffPairSkewViolations(null);
  }

  /**
   * Returns all differential-pair intra-pair skew violations, evaluating both physical length
   * limits and explicit time-domain ({@code maxSkewPs}) limits. When {@code unevaluableOut} is
   * non-null, explicit time-domain pairs missing a propagation delay model on either leg are
   * recorded there instead of silently falling back to physical length.
   */
  public List<DiffPairSkewViolation> getAllDiffPairSkewViolations(List<String> unevaluableOut) {
    if (board == null
        || board.rules == null
        || board.rules.differentialPairs == null
        || board.rules.differentialPairs.isEmpty()) {
      return Collections.emptyList();
    }
    List<DiffPairSkewViolation> violations = new ArrayList<>();
    for (DifferentialPair pair : board.rules.differentialPairs.all()) {
      if (pair == null
          || !pair.hasAnySkewLimit()
          || pair.positiveNet() == null
          || pair.negativeNet() == null) {
        continue;
      }
      double positiveBoard = pair.positiveNet().getLogicalEffectiveLengthBoardUnits();
      double negativeBoard = pair.negativeNet().getLogicalEffectiveLengthBoardUnits();
      if (positiveBoard <= 0.0 || negativeBoard <= 0.0) {
        continue;
      }
      if (!isLogicalNetFullyRouted(pair.positiveNet())
          || !isLogicalNetFullyRouted(pair.negativeNet())) {
        continue;
      }
      double skewBoard = Math.abs(positiveBoard - negativeBoard);
      Double posPs = pair.positiveNet().getLogicalEffectiveDelayPs();
      Double negPs = pair.negativeNet().getLogicalEffectiveDelayPs();
      Double skewPs = (posPs != null && negPs != null) ? Math.abs(posPs - negPs) : null;

      boolean timeDomainViolation = false;
      if (pair.hasMaxSkewPs()) {
        if (skewPs == null) {
          String msg =
              String.format(
                  Locale.US,
                  "Differential pair '%s' specifies max_skew_ps (%.2f ps), but at least one leg"
                      + " lacks an applicable propagation delay model; skipping time-domain check.",
                  pair.baseName(),
                  pair.maxSkewPs());
          FRLogger.warn(msg);
          if (unevaluableOut != null) {
            unevaluableOut.add(msg);
          }
        } else if (skewPs > pair.maxSkewPs()) {
          timeDomainViolation = true;
        }
      }

      boolean physicalViolation = pair.hasMaxSkew() && skewBoard > pair.maxSkew();
      if (timeDomainViolation || physicalViolation) {
        violations.add(
            new DiffPairSkewViolation(
                pair,
                PhysicalLengthUnits.boardToMm(positiveBoard, board.communication),
                PhysicalLengthUnits.boardToMm(negativeBoard, board.communication),
                PhysicalLengthUnits.boardToMm(skewBoard, board.communication),
                PhysicalLengthUnits.boardToMm(pair.maxSkew(), board.communication),
                skewPs));
      }
    }
    return violations;
  }

  private List<Net> getLogicalSubnets(Net logicalNet) {
    if (logicalNet == null || board == null || board.rules == null || board.rules.nets == null) {
      return Collections.emptyList();
    }
    if (logicalNet.name == null) {
      return List.of(logicalNet);
    }
    List<Net> subnets = new ArrayList<>();
    int maxNetNo = board.rules.nets.maxNetNumber();
    for (int netNo = 1; netNo <= maxNetNo; netNo++) {
      Net sub = board.rules.nets.get(netNo);
      if (sub != null && logicalNet.name.equals(sub.name)) {
        subnets.add(sub);
      }
    }
    return subnets;
  }

  private boolean isLogicalNetFullyRouted(Net logicalNet) {
    List<Net> subnets = getLogicalSubnets(logicalNet);
    if (subnets.isEmpty()) {
      return false;
    }
    for (Net sub : subnets) {
      NetIncompletes inc = getNetIncompletes(sub.netNumber);
      if (inc == null || !inc.incompletes.isEmpty()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Returns all differential-pair coupling violations (cross-layer splits, spacing deviations, or
   * exceeded {@code maxUncoupledLength}), exempting pad/via breakouts and {@code SHOVE_FIXED}
   * skew-tuning meanders.
   */
  public List<DiffPairCouplingViolation> getAllDiffPairCouplingViolations() {
    if (board == null
        || board.rules == null
        || board.rules.differentialPairs == null
        || board.rules.differentialPairs.isEmpty()) {
      return Collections.emptyList();
    }
    List<DiffPairCouplingViolation> violations = new ArrayList<>();
    List<app.freerouting.board.trace.PolylineTrace> posTraces = new ArrayList<>();
    List<app.freerouting.board.trace.PolylineTrace> negTraces = new ArrayList<>();
    java.util.Set<app.freerouting.board.trace.PolylineTrace> seenPos =
        Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    java.util.Set<app.freerouting.board.trace.PolylineTrace> seenNeg =
        Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    for (DifferentialPair pair : board.rules.differentialPairs.all()) {
      if (pair == null
          || !pair.hasCoupledSpacing()
          || pair.positiveNet() == null
          || pair.negativeNet() == null) {
        continue;
      }
      if (!isLogicalNetFullyRouted(pair.positiveNet())
          || !isLogicalNetFullyRouted(pair.negativeNet())) {
        continue;
      }

      posTraces.clear();
      negTraces.clear();
      seenPos.clear();
      seenNeg.clear();
      boolean posClassShoveFixed = false;
      for (Net sub : getLogicalSubnets(pair.positiveNet())) {
        if (sub.getNetClass() != null && sub.getNetClass().isShoveFixed()) {
          posClassShoveFixed = true;
        }
        for (Item item : board.getConnectableItems(sub.netNumber)) {
          if (item instanceof app.freerouting.board.trace.PolylineTrace pt
              && pt.isOnTheBoard()
              && seenPos.add(pt)) {
            posTraces.add(pt);
          }
        }
      }
      boolean negClassShoveFixed = false;
      for (Net sub : getLogicalSubnets(pair.negativeNet())) {
        if (sub.getNetClass() != null && sub.getNetClass().isShoveFixed()) {
          negClassShoveFixed = true;
        }
        for (Item item : board.getConnectableItems(sub.netNumber)) {
          if (item instanceof app.freerouting.board.trace.PolylineTrace pt
              && pt.isOnTheBoard()
              && seenNeg.add(pt)) {
            negTraces.add(pt);
          }
        }
      }
      if (posTraces.isEmpty() || negTraces.isEmpty()) {
        continue;
      }

      double targetGap = pair.coupledSpacing();
      double minGapTol = PhysicalLengthUnits.mmToBoard(0.0025, board.communication);
      double gapTol = Math.max(minGapTol, targetGap * 0.5);
      int searchMargin =
          (int) Math.ceil(targetGap * 4.0)
              + (int) Math.ceil(PhysicalLengthUnits.mmToBoard(0.04, board.communication));

      CouplingSideStats posStats =
          evaluateCouplingSide(
              posTraces, negTraces, posClassShoveFixed, targetGap, gapTol, searchMargin);
      CouplingSideStats negStats =
          evaluateCouplingSide(
              negTraces, posTraces, negClassShoveFixed, targetGap, gapTol, searchMargin);

      double uncoupledBoard = Math.max(posStats.uncoupledBoard(), negStats.uncoupledBoard());
      double maxGapDeviationBoard =
          Math.max(posStats.maxGapDeviationBoard(), negStats.maxGapDeviationBoard());
      boolean layerMismatch = posStats.layerMismatch() || negStats.layerMismatch();
      boolean missingSameLayerPartner =
          posStats.missingSameLayerPartner() || negStats.missingSameLayerPartner();

      boolean exceededUncoupled =
          pair.hasMaxUncoupledLength()
              ? uncoupledBoard > pair.maxUncoupledLength()
              : (missingSameLayerPartner
                  || (uncoupledBoard > targetGap * 8.0 && maxGapDeviationBoard > gapTol));
      if (layerMismatch || exceededUncoupled) {
        violations.add(
            new DiffPairCouplingViolation(
                pair,
                PhysicalLengthUnits.boardToMm(pair.maxUncoupledLength(), board.communication),
                PhysicalLengthUnits.boardToMm(uncoupledBoard, board.communication),
                PhysicalLengthUnits.boardToMm(targetGap, board.communication),
                PhysicalLengthUnits.boardToMm(maxGapDeviationBoard, board.communication),
                layerMismatch));
      }
    }
    return violations;
  }

  private record CouplingSideStats(
      double uncoupledBoard,
      double maxGapDeviationBoard,
      boolean layerMismatch,
      boolean missingSameLayerPartner) {}

  private static CouplingSideStats evaluateCouplingSide(
      List<app.freerouting.board.trace.PolylineTrace> primaryTraces,
      List<app.freerouting.board.trace.PolylineTrace> partnerTraces,
      boolean classShoveFixed,
      double targetGap,
      double gapTol,
      int searchMargin) {
    double uncoupledBoard = 0.0;
    double maxGapDeviationBoard = 0.0;
    boolean layerMismatch = false;
    boolean missingSameLayerPartner = false;
    List<double[]> coupledIntervals = new ArrayList<>();

    for (app.freerouting.board.trace.PolylineTrace pt : primaryTraces) {
      if (pt.isShoveFixed() && !classShoveFixed) {
        // Exempt post-route DifferentialPairSkewTuner meander bumps.
        continue;
      }
      var poly = pt.polyline();
      if (poly == null || poly.cornerCount() < 2) {
        continue;
      }
      int segCount = poly.cornerCount() - 1;
      for (int i = 0; i < segCount; i++) {
        var a0 = poly.cornerApprox(i);
        var a1 = poly.cornerApprox(i + 1);
        double dx = a1.x - a0.x;
        double dy = a1.y - a0.y;
        double segLen = Math.hypot(dx, dy);
        if (segLen <= 1e-6) {
          continue;
        }
        double ux = dx / segLen;
        double uy = dy / segLen;
        double minX = Math.min(a0.x, a1.x) - searchMargin;
        double maxX = Math.max(a0.x, a1.x) + searchMargin;
        double minY = Math.min(a0.y, a1.y) - searchMargin;
        double maxY = Math.max(a0.y, a1.y) + searchMargin;
        app.freerouting.geometry.planar.IntBox segBox =
            new app.freerouting.geometry.planar.IntBox(
                (int) Math.floor(minX),
                (int) Math.floor(minY),
                (int) Math.ceil(maxX),
                (int) Math.ceil(maxY));

        coupledIntervals.clear();
        boolean foundSameLayer = false;
        boolean foundOtherLayer = false;
        double maxUncoupledDev = 0.0;
        List<double[]> candidateSamples = new ArrayList<>();

        for (app.freerouting.board.trace.PolylineTrace nt : partnerTraces) {
          if (!segBox.intersects(nt.boundingBox())) {
            continue;
          }
          var nPoly = nt.polyline();
          if (nPoly == null || nPoly.cornerCount() < 2) {
            continue;
          }
          boolean sameLayer = nt.getLayer() == pt.getLayer();
          double hwSum = pt.getHalfWidth() + nt.getHalfWidth();
          for (int j = 0; j < nPoly.cornerCount() - 1; j++) {
            var b0 = nPoly.cornerApprox(j);
            var b1 = nPoly.cornerApprox(j + 1);
            double bMinX = Math.min(b0.x, b1.x);
            double bMaxX = Math.max(b0.x, b1.x);
            double bMinY = Math.min(b0.y, b1.y);
            double bMaxY = Math.max(b0.y, b1.y);
            if (bMaxX < minX || bMinX > maxX || bMaxY < minY || bMinY > maxY) {
              continue;
            }
            double s0 = (b0.x - a0.x) * ux + (b0.y - a0.y) * uy;
            double s1 = (b1.x - a0.x) * ux + (b1.y - a0.y) * uy;
            double tMin = Math.max(0.0, Math.min(s0, s1));
            double tMax = Math.min(segLen, Math.max(s0, s1));
            if (tMax <= tMin + 1e-6) {
              continue;
            }
            if (!sameLayer) {
              foundOtherLayer = true;
              continue;
            }
            foundSameLayer = true;

            // Partition [tMin, tMax] at any interior line-line intersection (and midpoint) so
            // distance dips inside an interval (e.g. a crossing partner) cannot pass undetected.
            double[] knots =
                buildSubintervalKnots(a0.x, a0.y, ux, uy, b0.x, b0.y, b1.x, b1.y, tMin, tMax);
            for (int m = 0; m < knots.length - 1; m++) {
              double p = knots[m];
              double q = knots[m + 1];
              if (q <= p + 1e-6) {
                continue;
              }
              double dP =
                  pointToSegmentDistance(a0.x + p * ux, a0.y + p * uy, b0.x, b0.y, b1.x, b1.y);
              double dQ =
                  pointToSegmentDistance(a0.x + q * ux, a0.y + q * uy, b0.x, b0.y, b1.x, b1.y);
              double devP = Math.abs(Math.max(0.0, dP - hwSum) - targetGap);
              double devQ = Math.abs(Math.max(0.0, dQ - hwSum) - targetGap);
              boolean pOk = devP <= gapTol;
              boolean qOk = devQ <= gapTol;
              if (pOk && qOk) {
                coupledIntervals.add(new double[] {p, q});
              } else if (pOk || qOk) {
                double lo = p;
                double hi = q;
                for (int k = 0; k < 10; k++) {
                  double mid = 0.5 * (lo + hi);
                  double dMid =
                      pointToSegmentDistance(
                          a0.x + mid * ux, a0.y + mid * uy, b0.x, b0.y, b1.x, b1.y);
                  boolean midOk = Math.abs(Math.max(0.0, dMid - hwSum) - targetGap) <= gapTol;
                  if (pOk == midOk) {
                    lo = mid;
                  } else {
                    hi = mid;
                  }
                }
                double split = 0.5 * (lo + hi);
                if (pOk && split > p + 1e-6) {
                  coupledIntervals.add(new double[] {p, split});
                  candidateSamples.add(new double[] {split, q, devQ});
                } else if (qOk && q > split + 1e-6) {
                  coupledIntervals.add(new double[] {split, q});
                  candidateSamples.add(new double[] {p, split, devP});
                }
              } else {
                candidateSamples.add(new double[] {p, q, Math.max(devP, devQ)});
              }
            }
          }
        }

        double coupledLen = mergedIntervalLength(coupledIntervals);
        double uncoupledLen = Math.max(0.0, segLen - coupledLen);
        boolean breakout = isBreakoutSegment(pt, a0.x, a0.y, a1.x, a1.y);

        if (!foundSameLayer) {
          if (foundOtherLayer) {
            layerMismatch = true;
          } else if (!breakout) {
            missingSameLayerPartner = true;
          }
          if (!breakout) {
            uncoupledBoard += segLen;
          }
        } else if (uncoupledLen > 1e-6 && !breakout) {
          uncoupledBoard += uncoupledLen;
          for (double[] sample : candidateSamples) {
            double midT = 0.5 * (sample[0] + sample[1]);
            if (!isCoveredByIntervals(coupledIntervals, midT) && sample[2] > maxUncoupledDev) {
              maxUncoupledDev = sample[2];
            }
          }
          if (maxUncoupledDev <= gapTol && uncoupledLen > 1e-6) {
            // Partner left searchMargin for part of this segment; deviation exceeds gapTol.
            maxUncoupledDev = Math.max(maxUncoupledDev, Math.max(0.0, searchMargin - targetGap));
          }
          if (maxUncoupledDev > maxGapDeviationBoard) {
            maxGapDeviationBoard = maxUncoupledDev;
          }
        }
      }
    }
    return new CouplingSideStats(
        uncoupledBoard, maxGapDeviationBoard, layerMismatch, missingSameLayerPartner);
  }

  private static double[] buildSubintervalKnots(
      double ax,
      double ay,
      double ux,
      double uy,
      double b0x,
      double b0y,
      double b1x,
      double b1y,
      double tMin,
      double tMax) {
    double bdx = b1x - b0x;
    double bdy = b1y - b0y;
    double denom = ux * bdy - uy * bdx;
    if (Math.abs(denom) > 1e-9) {
      double tCross = ((b0x - ax) * bdy - (b0y - ay) * bdx) / denom;
      if (tCross > tMin + 1e-6 && tCross < tMax - 1e-6) {
        double[] knots = new double[] {tMin, tCross, tMax};
        java.util.Arrays.sort(knots);
        return knots;
      }
    }
    return new double[] {tMin, tMax};
  }

  private static boolean isCoveredByIntervals(List<double[]> sortedMerged, double t) {
    for (double[] iv : sortedMerged) {
      if (t >= iv[0] && t <= iv[1]) {
        return true;
      }
    }
    return false;
  }

  private static double mergedIntervalLength(List<double[]> intervals) {
    if (intervals.isEmpty()) {
      return 0.0;
    }
    intervals.sort((a, b) -> Double.compare(a[0], b[0]));
    double total = 0.0;
    double curStart = intervals.get(0)[0];
    double curEnd = intervals.get(0)[1];
    for (int i = 1; i < intervals.size(); i++) {
      double[] iv = intervals.get(i);
      if (iv[0] <= curEnd) {
        curEnd = Math.max(curEnd, iv[1]);
      } else {
        total += curEnd - curStart;
        curStart = iv[0];
        curEnd = iv[1];
      }
    }
    return total + (curEnd - curStart);
  }

  private static boolean isBreakoutSegment(
      app.freerouting.board.trace.PolylineTrace trace,
      double a0x,
      double a0y,
      double a1x,
      double a1y) {
    double tol = trace.getHalfWidth() * 2.0 + 10.0;
    for (Item contact : trace.getNormalContacts()) {
      app.freerouting.geometry.planar.FloatPoint center = null;
      if (contact instanceof app.freerouting.board.model.items.Pin pin) {
        center = pin.getCenter().toFloat();
      } else if (contact instanceof app.freerouting.board.model.items.Via via) {
        center = via.getCenter().toFloat();
      }
      if (center != null
          && (Math.hypot(center.x - a0x, center.y - a0y) <= tol
              || Math.hypot(center.x - a1x, center.y - a1y) <= tol)) {
        return true;
      }
    }
    return false;
  }

  private static double segmentToSegmentDistance(
      double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
    return Math.min(
        Math.min(
            pointToSegmentDistance(ax, ay, cx, cy, dx, dy),
            pointToSegmentDistance(bx, by, cx, cy, dx, dy)),
        Math.min(
            pointToSegmentDistance(cx, cy, ax, ay, bx, by),
            pointToSegmentDistance(dx, dy, ax, ay, bx, by)));
  }

  private static double pointToSegmentDistance(
      double px, double py, double ax, double ay, double bx, double by) {
    double vx = bx - ax;
    double vy = by - ay;
    double lenSq = vx * vx + vy * vy;
    if (lenSq <= 1e-12) {
      return Math.hypot(px - ax, py - ay);
    }
    double t = Math.max(0.0, Math.min(1.0, ((px - ax) * vx + (py - ay) * vy) / lenSq));
    return Math.hypot(px - (ax + t * vx), py - (ay + t * vy));
  }

  /** Returns all matched-length group skew/phase violations across routed group members. */
  public List<MatchedGroupViolation> getAllMatchedGroupViolations() {
    return getAllMatchedGroupViolations(null);
  }

  /**
   * Returns all matched-length group violations, optionally collecting explicit time-domain groups
   * that cannot be evaluated because at least one routed member lacks a propagation delay model.
   */
  public List<MatchedGroupViolation> getAllMatchedGroupViolations(List<String> unevaluableOut) {
    if (board == null
        || board.rules == null
        || board.rules.matchedLengthGroups == null
        || board.rules.matchedLengthGroups.isEmpty()) {
      return Collections.emptyList();
    }
    List<MatchedGroupViolation> violations = new ArrayList<>();
    Map<String, List<Net>> ciNetMap = null;
    for (MatchedLengthGroup group : board.rules.matchedLengthGroups.all()) {
      if (group == null || group.netNames().isEmpty()) {
        continue;
      }
      List<Net> routedMembers = new ArrayList<>();
      for (String rawName : group.netNames()) {
        Collection<Net> subnets = board.rules.nets.get(rawName);
        if (subnets == null || subnets.isEmpty()) {
          if (ciNetMap == null) {
            ciNetMap = new HashMap<>();
            int maxNet = board.rules.nets.maxNetNumber();
            for (int i = 1; i <= maxNet; i++) {
              Net candidate = board.rules.nets.get(i);
              if (candidate != null && candidate.name != null) {
                ciNetMap
                    .computeIfAbsent(
                        candidate.name.toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>())
                    .add(candidate);
              }
            }
          }
          subnets =
              ciNetMap.getOrDefault(
                  rawName.toLowerCase(java.util.Locale.ROOT), Collections.emptyList());
        }
        if (subnets.isEmpty()) {
          continue;
        }
        boolean allRouted = true;
        for (Net sub : subnets) {
          NetIncompletes inc = getNetIncompletes(sub.netNumber);
          if (inc == null || !inc.incompletes.isEmpty()) {
            allRouted = false;
            break;
          }
        }
        if (allRouted) {
          Net primary = subnets.iterator().next();
          if (primary.getLogicalEffectiveLengthBoardUnits() > 0.0) {
            routedMembers.add(primary);
          }
        }
      }
      if (routedMembers.size() < 2) {
        continue;
      }

      boolean explicitTimeDomain =
          group.targetDelayPs() > 0.0
              || group.tolerancePs() > 0.0
              || group.phaseFrequencyHz() > 0.0;
      boolean checkPs = explicitTimeDomain;
      if (!checkPs) {
        for (Net m : routedMembers) {
          var netClass = m.getNetClass();
          var profile = netClass != null ? netClass.getTuningProfile(board.rules) : null;
          if (profile != null && profile.enableTimeDomainTuning()) {
            checkPs = true;
            break;
          }
        }
      }

      double[] cachedPs = new double[routedMembers.size()];
      boolean missingDelayModel = false;
      if (checkPs) {
        for (int i = 0; i < routedMembers.size(); i++) {
          Double ps = routedMembers.get(i).getLogicalEffectiveDelayPs();
          if (ps == null) {
            missingDelayModel = true;
            break;
          }
          cachedPs[i] = ps;
        }
      }
      if (missingDelayModel) {
        if (explicitTimeDomain) {
          String msg =
              "Matched-length group '"
                  + group.name()
                  + "' specifies time-domain constraints, but at least one member lacks an"
                  + " applicable propagation delay model; skipping physical-length fallback.";
          app.freerouting.logger.FRLogger.warn(msg);
          if (unevaluableOut != null) {
            unevaluableOut.add(msg);
          }
          continue;
        }
        checkPs = false;
      }

      long[] cachedNm = new long[routedMembers.size()];
      for (int i = 0; i < routedMembers.size(); i++) {
        cachedNm[i] = routedMembers.get(i).getLogicalEffectiveLengthNm();
      }

      if (checkPs) {
        double minPs = Double.MAX_VALUE;
        double maxPs = 0.0;
        for (double ps : cachedPs) {
          minPs = Math.min(minPs, ps);
          maxPs = Math.max(maxPs, ps);
        }
        double refPs = group.targetDelayPs() > 0.0 ? Math.max(group.targetDelayPs(), maxPs) : maxPs;
        double deltaPs = Math.max(0.0, refPs - minPs);
        double tolPs = group.effectiveTolerancePs(refPs);
        if (deltaPs > tolPs + 1e-6) {
          long minNm = Long.MAX_VALUE;
          long maxNm = 0L;
          for (long nm : cachedNm) {
            minNm = Math.min(minNm, nm);
            maxNm = Math.max(maxNm, nm);
          }
          violations.add(
              new MatchedGroupViolation(
                  group,
                  PhysicalLengthUnits.nmToMm(Math.max(0L, maxNm - minNm)),
                  PhysicalLengthUnits.nmToMm(group.effectiveToleranceNm(maxNm)),
                  deltaPs,
                  tolPs));
        }
      } else {
        long minNm = Long.MAX_VALUE;
        long maxNm = 0L;
        for (long nm : cachedNm) {
          minNm = Math.min(minNm, nm);
          maxNm = Math.max(maxNm, nm);
        }
        long refNm = group.targetLengthNm() > 0L ? Math.max(group.targetLengthNm(), maxNm) : maxNm;
        long deltaNm = Math.max(0L, refNm - minNm);
        long tolNm = group.effectiveToleranceNm(refNm);
        if (deltaNm > tolNm) {
          violations.add(
              new MatchedGroupViolation(
                  group,
                  PhysicalLengthUnits.nmToMm(deltaNm),
                  PhysicalLengthUnits.nmToMm(tolNm),
                  null,
                  null));
        }
      }
    }
    return violations;
  }

  private static KiCadDrcViolation convertToDrcViolation(MatchedGroupViolation v) {
    String psPart =
        (v.maxDeltaPs() != null && v.allowedTolerancePs() != null)
            ? String.format(
                Locale.US,
                " (delay delta %.2f ps > %.2f ps)",
                v.maxDeltaPs(),
                v.allowedTolerancePs())
            : "";
    String desc =
        String.format(
            Locale.US,
            "Matched group '%s' skew %.3f mm exceeds tolerance %.3f mm%s",
            v.group().name(),
            v.maxDeltaMm(),
            v.allowedToleranceMm(),
            psPart);
    return new KiCadDrcViolation("matched_group_skew", desc, "error", Collections.emptyList());
  }

  private static KiCadDrcViolation convertToDrcViolation(DiffPairCouplingViolation v) {
    String desc =
        String.format(
            Locale.US,
            "Differential pair '%s' coupling violation (layerMismatch=%s, uncoupled=%.3f mm,"
                + " maxUncoupled=%.3f mm, targetGap=%.3f mm, maxDev=%.3f mm)",
            v.pair().baseName(),
            v.layerMismatch(),
            v.measuredUncoupledMm(),
            v.maxUncoupledAllowedMm(),
            v.targetGapMm(),
            v.maxGapDeviationMm());
    return new KiCadDrcViolation("diff_pair_coupling", desc, "error", Collections.emptyList());
  }

  private static KiCadDrcViolation convertToDrcViolation(NetLengthViolation v) {
    String desc =
        String.format(
            Locale.US,
            "Net '%s' effective length %.3f mm violates constraint (min=%.3f mm, max=%.3f mm, delta=%.3f mm)",
            v.net().name,
            v.effectiveLengthMm(),
            v.minLengthMm(),
            v.maxLengthMm(),
            v.deltaMm());
    return new KiCadDrcViolation("length_out_of_range", desc, "error", Collections.emptyList());
  }

  private static KiCadDrcViolation convertToDrcViolation(DiffPairSkewViolation v) {
    String desc;
    if (v.pair().hasMaxSkewPs() && v.skewPs() != null && v.skewPs() > v.pair().maxSkewPs()) {
      desc =
          String.format(
              Locale.US,
              "Differential pair '%s' delay skew %.2f ps (%.3f mm) exceeds max skew %.2f ps"
                  + " (%s=%.3f mm, %s=%.3f mm)",
              v.pair().baseName(),
              v.skewPs(),
              v.skewMm(),
              v.pair().maxSkewPs(),
              v.pair().positiveNet().name,
              v.positiveLengthMm(),
              v.pair().negativeNet().name,
              v.negativeLengthMm());
    } else {
      String psSuffix =
          (v.skewPs() != null) ? String.format(Locale.US, " (%.2f ps)", v.skewPs()) : "";
      desc =
          String.format(
              Locale.US,
              "Differential pair '%s' skew %.3f mm%s exceeds max skew %.3f mm (%s=%.3f mm,"
                  + " %s=%.3f mm)",
              v.pair().baseName(),
              v.skewMm(),
              psSuffix,
              v.maxSkewMm(),
              v.pair().positiveNet().name,
              v.positiveLengthMm(),
              v.pair().negativeNet().name,
              v.negativeLengthMm());
    }
    return new KiCadDrcViolation("diff_pair_skew", desc, "error", Collections.emptyList());
  }

  /** Returns the total number of nets that violate length restrictions. */
  public int getLengthViolationCount() {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    int result = 0;
    for (int i = 0; i < netIncompletes.length; i++) {
      if (netIncompletes[i].getLengthViolation() != 0) {
        ++result;
      }
    }
    return result;
  }

  /** Returns the magnitude of the length violation for the specified net. */
  public double getLengthViolation(int netNumber) {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    if (netNumber <= 0 || netNumber > netIncompletes.length) {
      return 0;
    }
    return netIncompletes[netNumber - 1].getLengthViolation();
  }

  /**
   * Recalculates length matching violations for all nets.
   *
   * @return true if the status of any length violation has changed.
   */
  public boolean recalculateLengthViolations() {
    if (netIncompletes == null) {
      calculateAllIncompletes();
      return true; // Technically changed from nothing to something
    }
    boolean result = false;
    for (int i = 0; i < netIncompletes.length; i++) {
      if (netIncompletes[i].calcLengthViolation()) {
        result = true;
      }
    }
    return result;
  }

  /** Retrieves all airlines (incomplete connections) for the entire board. */
  public AirLine[] getAllAirlines() {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    int count = getIncompleteCount();
    AirLine[] result = new AirLine[count];
    int currentIndex = 0;
    for (int i = 0; i < netIncompletes.length; i++) {
      Collection<AirLine> currentList = netIncompletes[i].incompletes;
      for (AirLine currentLine : currentList) {
        result[currentIndex] = currentLine;
        ++currentIndex;
      }
    }
    return result;
  }

  /**
   * Gets the NetIncompletes object for a specific net. Useful for drawing or detailed inspection.
   */
  public NetIncompletes getNetIncompletes(int netNumber) {
    if (netIncompletes == null) {
      calculateAllIncompletes();
    }
    if (netNumber <= 0 || netNumber > netIncompletes.length) {
      return null;
    }
    return netIncompletes[netNumber - 1];
  }

  /**
   * Generates a JSON string of the DRC report.
   *
   * @param sourceFile Name of the source file
   * @param coordinateUnit Unit for coordinates
   * @return JSON string of the DRC report
   */
  public String generateReportJson(String sourceFile, String coordinateUnit) {
    KiCadDrcReport report = generateReport(sourceFile, coordinateUnit);
    return GsonProvider.GSON.toJson(report);
  }

  /**
   * Generates a concise diagnostic summary of DRC violations with component context, spatial
   * congestion clustering, and layout auto-correction hints.
   *
   * @return structured DrcSummaryResponse
   */
  public DrcSummaryResponse generateSummary() {
    DrcSummaryResponse summary = new DrcSummaryResponse();

    Collection<ClearanceViolation> violations = getAllClearanceViolations();
    summary.clearanceViolationsCount = violations.size();

    Collection<UnconnectedItems> unconnecteds = getAllUnconnectedItems();
    Set<Integer> unconnectedNetNumbers = new java.util.HashSet<>();
    int danglingStubsCount = 0;
    for (UnconnectedItems u : unconnecteds) {
      if ("track_dangling".equals(u.type) || "via_dangling".equals(u.type)) {
        danglingStubsCount++;
      } else if (u.firstItem != null && u.firstItem.netCount() > 0) {
        unconnectedNetNumbers.add(u.firstItem.getNetNumber(0));
      } else {
        danglingStubsCount++;
      }
    }

    // 1. Process clearance violations
    for (ClearanceViolation v : violations) {
      String layerName =
          (v.layer >= 0 && v.layer < board.layerStructure.layers.length)
              ? board.layerStructure.layers[v.layer].name
              : ("Layer " + v.layer);

      String item1Desc = formatItemWithContext(v.firstItem);
      String item2Desc = formatItemWithContext(v.secondItem);

      double expectedMm = v.expectedClearance / 10000.0;
      double actualMm = v.actualClearance / 10000.0;
      double shortfallMm = Math.max(0.0, (v.expectedClearance - v.actualClearance) / 10000.0);

      String explanation =
          String.format(
              Locale.US,
              "Clearance violation between %s and %s on %s: required %.3f mm, found %.3f mm (shortfall: %.3f mm).",
              item1Desc,
              item2Desc,
              layerName,
              expectedMm,
              actualMm,
              shortfallMm);

      List<String> items = List.of(item1Desc, item2Desc);
      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              "clearance",
              "error",
              layerName,
              explanation,
              expectedMm,
              actualMm,
              shortfallMm,
              items));
    }

    // 2. Process unconnected items
    for (UnconnectedItems u : unconnecteds) {
      String item1Desc = formatItemWithContext(u.firstItem);
      String item2Desc = u.secondItem != null ? formatItemWithContext(u.secondItem) : null;

      String netName = "unknown";
      if (u.firstItem != null && u.firstItem.netCount() > 0) {
        Net net = board.rules.nets.get(u.firstItem.getNetNumber(0));
        if (net != null) {
          netName = net.name;
        }
      }

      String explanation;
      if ("track_dangling".equals(u.type)) {
        explanation = "Dangling trace segment on net [" + netName + "] with unconnected endpoint.";
      } else if ("via_dangling".equals(u.type)) {
        explanation = "Dangling via on net [" + netName + "] connected on at most one layer.";
      } else if (item2Desc != null) {
        explanation =
            String.format(
                Locale.US,
                "Unconnected net [%s]: break between %s and %s (%d elements).",
                netName,
                item1Desc,
                item2Desc,
                u.allItems.size());
      } else {
        explanation = "Unconnected item on net [" + netName + "]: " + item1Desc + ".";
      }

      List<String> items = new ArrayList<>();
      if (u.firstItem != null) {
        items.add(item1Desc);
      }
      if (item2Desc != null) {
        items.add(item2Desc);
      }

      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              u.type, "warning", "all", explanation, null, null, null, items));
    }

    // 3. Process zone island violations
    Collection<ZoneIslandViolation> zoneViolations = getZoneIslandViolations();
    for (ZoneIslandViolation zv : zoneViolations) {
      String layerName =
          (zv.layer >= 0 && zv.layer < board.layerStructure.layers.length)
              ? board.layerStructure.layers[zv.layer].name
              : ("Layer " + zv.layer);
      Net net = board.rules.nets.get(zv.netNumber);
      String netName = (net != null) ? net.name : ("Net " + zv.netNumber);

      List<String> items = new ArrayList<>();
      items.add("Zone on " + layerName + " [" + netName + "]");
      for (Item it : zv.itemsInIsland) {
        items.add(formatItemWithContext(it));
      }

      String explanation;
      String severity;
      if ("isolated_island_unconnected".equals(zv.type)) {
        severity = "error";
        if (zv.netNumber > 0) {
          unconnectedNetNumbers.add(zv.netNumber);
        } else {
          danglingStubsCount++;
        }
        explanation =
            String.format(
                Locale.US,
                "Copper pour on %s [net %s] is fragmented: island contains %d pin(s)/via(s) disconnected from main pour.",
                layerName,
                netName,
                zv.itemsInIsland.size());
      } else {
        severity = "warning";
        double areaMm2 =
            zv.getAreaInBoardUnits()
                / (board.communication.getResolution(Unit.MM)
                    * board.communication.getResolution(Unit.MM));
        explanation =
            String.format(
                Locale.US,
                "Dead copper island detected on %s [net %s]: area %.2f mm² with no electrical connections.",
                layerName,
                netName,
                areaMm2);
      }

      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              zv.type, severity, layerName, explanation, null, null, null, items));
    }

    summary.unconnectedNetsCount = unconnectedNetNumbers.size() + danglingStubsCount;

    // 3b. Process effective-length and differential-pair skew violations
    List<NetLengthViolation> lengthViolations = getAllLengthViolations();
    summary.lengthViolationsCount = lengthViolations.size();
    for (NetLengthViolation lv : lengthViolations) {
      String explanation =
          String.format(
              Locale.US,
              "Net '%s' effective length %.3f mm is outside [%.3f, %.3f] mm (delta %.3f mm).",
              lv.net().name,
              lv.effectiveLengthMm(),
              lv.minLengthMm(),
              lv.maxLengthMm(),
              lv.deltaMm());
      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              "length_out_of_range",
              "error",
              "all",
              explanation,
              null,
              null,
              null,
              List.of("Net " + lv.net().name)));
    }

    List<String> unevaluableRules = new ArrayList<>();
    List<DiffPairSkewViolation> skewViolations = getAllDiffPairSkewViolations(unevaluableRules);
    summary.diffPairSkewViolationsCount = skewViolations.size();
    for (DiffPairSkewViolation sv : skewViolations) {
      String explanation;
      if (sv.pair().hasMaxSkewPs() && sv.skewPs() != null && sv.skewPs() > sv.pair().maxSkewPs()) {
        explanation =
            String.format(
                Locale.US,
                "Differential pair '%s' delay skew %.2f ps (%.3f mm) exceeds max skew %.2f ps.",
                sv.pair().baseName(),
                sv.skewPs(),
                sv.skewMm(),
                sv.pair().maxSkewPs());
      } else {
        explanation =
            String.format(
                Locale.US,
                "Differential pair '%s' skew %.3f mm%s exceeds max skew %.3f mm.",
                sv.pair().baseName(),
                sv.skewMm(),
                (sv.skewPs() != null) ? String.format(Locale.US, " (%.2f ps)", sv.skewPs()) : "",
                sv.maxSkewMm());
      }
      DrcSummaryResponse.DiagnosticViolation diag =
          new DrcSummaryResponse.DiagnosticViolation(
              "diff_pair_skew",
              "error",
              "all",
              explanation,
              null,
              null,
              null,
              List.of(
                  "Net " + sv.pair().positiveNet().name, "Net " + sv.pair().negativeNet().name));
      diag.skewPs = sv.skewPs();
      summary.violations.add(diag);
    }

    List<DiffPairCouplingViolation> couplingViolations = getAllDiffPairCouplingViolations();
    summary.diffPairCouplingViolationsCount = couplingViolations.size();
    for (DiffPairCouplingViolation cv : couplingViolations) {
      String explanation =
          String.format(
              Locale.US,
              "Differential pair '%s' coupling violation (layerMismatch=%s, uncoupled=%.3f mm,"
                  + " targetGap=%.3f mm).",
              cv.pair().baseName(),
              cv.layerMismatch(),
              cv.measuredUncoupledMm(),
              cv.targetGapMm());
      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              "diff_pair_coupling",
              "error",
              "all",
              explanation,
              null,
              null,
              null,
              List.of(
                  "Net " + cv.pair().positiveNet().name, "Net " + cv.pair().negativeNet().name)));
    }

    List<MatchedGroupViolation> groupViolations = getAllMatchedGroupViolations(unevaluableRules);
    summary.matchedGroupViolationsCount = groupViolations.size();
    for (MatchedGroupViolation gv : groupViolations) {
      String explanation =
          String.format(
              Locale.US,
              "Matched group '%s' skew %.3f mm exceeds tolerance %.3f mm.",
              gv.group().name(),
              gv.maxDeltaMm(),
              gv.allowedToleranceMm());
      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              "matched_group_skew",
              "error",
              "all",
              explanation,
              null,
              null,
              null,
              gv.group().netNames()));
    }
    summary.unevaluableHighSpeedRules = unevaluableRules;
    summary.unevaluableHighSpeedRulesCount = unevaluableRules.size();
    for (String msg : unevaluableRules) {
      summary.violations.add(
          new DrcSummaryResponse.DiagnosticViolation(
              "unevaluable_high_speed_rule", "warning", "all", msg, null, null, null, List.of()));
    }
    summary.highSpeedNets = buildHighSpeedNetReports();

    // 4. Detect spatial congestion zones
    summary.congestionZones = detectCongestionZones(violations);

    // 5. Generate actionable hints
    summary.hints = generateActionableHints(violations, unconnecteds, summary.congestionZones);

    return summary;
  }

  private List<DrcSummaryResponse.HighSpeedNetReport> buildHighSpeedNetReports() {
    if (board == null || board.rules == null || board.rules.nets == null) {
      return List.of();
    }
    Set<String> matchedNetNames = new java.util.HashSet<>();
    if (board.rules.matchedLengthGroups != null) {
      for (MatchedLengthGroup group : board.rules.matchedLengthGroups.all()) {
        if (group != null) {
          for (String n : group.netNames()) {
            matchedNetNames.add(n.toLowerCase(Locale.ROOT));
          }
        }
      }
    }
    int maxNetNo = board.rules.nets.maxNetNumber();
    java.util.Map<String, Double> traceLengthByLogicalNet = new java.util.HashMap<>();
    for (int subNo = 1; subNo <= maxNetNo; subNo++) {
      Net sub = board.rules.nets.get(subNo);
      if (sub != null && sub.name != null) {
        traceLengthByLogicalNet.merge(
            sub.name.toLowerCase(Locale.ROOT), sub.getTraceLength(), Double::sum);
      }
    }
    java.util.Map<String, DrcSummaryResponse.HighSpeedNetReport> byLogicalNet =
        new java.util.LinkedHashMap<>();
    for (int netNo = 1; netNo <= maxNetNo; netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null || net.name == null) {
        continue;
      }
      String logicalKey = net.name.toLowerCase(Locale.ROOT);
      if (byLogicalNet.containsKey(logicalKey)) {
        continue;
      }
      boolean hasLength =
          net.getLengthConstraint() != null && net.getLengthConstraint().isConstrained();
      DifferentialPair pair =
          board.rules.differentialPairs != null
              ? board.rules.differentialPairs.findForNet(netNo)
              : null;
      boolean inMatchedGroup = matchedNetNames.contains(logicalKey);
      if (!hasLength && pair == null && !inMatchedGroup) {
        continue;
      }
      double traceBoard = traceLengthByLogicalNet.getOrDefault(logicalKey, 0.0);
      double traceMm = PhysicalLengthUnits.boardToMm(traceBoard, board.communication);
      double effectiveMm =
          PhysicalLengthUnits.boardToMm(
              net.getLogicalEffectiveLengthBoardUnits(), board.communication);
      double viaMm = Math.max(0.0, effectiveMm - traceMm);
      Double delayPs = net.getLogicalEffectiveDelayPs();
      String pairName = pair != null ? pair.baseName() : null;
      Double skewMm = null;
      Double skewPs = null;
      if (pair != null && pair.positiveNet() != null && pair.negativeNet() != null) {
        double posMm =
            PhysicalLengthUnits.boardToMm(
                pair.positiveNet().getLogicalEffectiveLengthBoardUnits(), board.communication);
        double negMm =
            PhysicalLengthUnits.boardToMm(
                pair.negativeNet().getLogicalEffectiveLengthBoardUnits(), board.communication);
        if (posMm > 0.0 && negMm > 0.0) {
          skewMm = Math.abs(posMm - negMm);
        }
        Double posPs = pair.positiveNet().getLogicalEffectiveDelayPs();
        Double negPs = pair.negativeNet().getLogicalEffectiveDelayPs();
        if (posPs != null && negPs != null) {
          skewPs = Math.abs(posPs - negPs);
        }
      }
      byLogicalNet.put(
          logicalKey,
          new DrcSummaryResponse.HighSpeedNetReport(
              net.name, effectiveMm, traceMm, viaMm, delayPs, pairName, skewMm, skewPs));
    }
    return new ArrayList<>(byLogicalNet.values());
  }

  private String formatItemWithContext(Item item) {
    if (item == null) {
      return "none";
    }
    StringBuilder sb = new StringBuilder();
    if (item instanceof Pin pin) {
      sb.append("Pin ");
      Component comp = board.components.get(pin.getComponentId());
      if (comp != null) {
        sb.append(comp.name).append(".");
        Package pkg = comp.getPackage();
        if (pkg != null && pin.pinIndex >= 0 && pin.pinIndex < pkg.pinCount()) {
          sb.append(pkg.getPin(pin.pinIndex).name);
        } else {
          sb.append(pin.pinIndex + 1);
        }
      } else {
        sb.append("#").append(pin.pinIndex + 1);
      }
    } else if (item instanceof Trace) {
      sb.append("Trace");
    } else if (item instanceof Via) {
      sb.append("Via");
    } else if (item instanceof ConductionArea) {
      sb.append("ConductionArea");
    } else {
      sb.append(item.getClass().getSimpleName());
    }

    if (item.netCount() > 0) {
      Net net = board.rules.nets.get(item.getNetNumber(0));
      if (net != null) {
        sb.append(" (net ").append(net.name).append(")");
      }
    }
    return sb.toString();
  }

  private List<DrcSummaryResponse.CongestionZone> detectCongestionZones(
      Collection<ClearanceViolation> violations) {
    List<DrcSummaryResponse.CongestionZone> zones = new ArrayList<>();
    if (violations.isEmpty()) {
      return zones;
    }

    // Simple centroid clustering with a 5.0 mm neighborhood threshold
    final double clusterRadiusMm = 5.0;
    List<Point> points = new ArrayList<>();
    for (ClearanceViolation v : violations) {
      if (v.shape != null) {
        points.add(v.shape.centreOfGravity().round());
      }
    }

    boolean[] visited = new boolean[points.size()];
    for (int i = 0; i < points.size(); i++) {
      if (visited[i]) {
        continue;
      }
      visited[i] = true;
      Point p1 = points.get(i);
      double p1Xmm = p1.toFloat().x / 10000.0;
      double p1Ymm = p1.toFloat().y / 10000.0;

      int clusterCount = 1;
      double sumX = p1Xmm;
      double sumY = p1Ymm;

      for (int j = i + 1; j < points.size(); j++) {
        if (visited[j]) {
          continue;
        }
        Point p2 = points.get(j);
        double p2Xmm = p2.toFloat().x / 10000.0;
        double p2Ymm = p2.toFloat().y / 10000.0;
        double dx = p1Xmm - p2Xmm;
        double dy = p1Ymm - p2Ymm;
        if (Math.hypot(dx, dy) <= clusterRadiusMm) {
          visited[j] = true;
          clusterCount++;
          sumX += p2Xmm;
          sumY += p2Ymm;
        }
      }

      if (clusterCount >= 2) {
        double avgX = sumX / clusterCount;
        double avgY = sumY / clusterCount;
        zones.add(
            new DrcSummaryResponse.CongestionZone(
                avgX,
                avgY,
                clusterRadiusMm,
                clusterCount,
                String.format(
                    Locale.US,
                    "High bottleneck concentration: %d violations within %.1f mm of (%.2f, %.2f) mm.",
                    clusterCount,
                    clusterRadiusMm,
                    avgX,
                    avgY)));
      }
    }
    return zones;
  }

  private List<String> generateActionableHints(
      Collection<ClearanceViolation> violations,
      Collection<UnconnectedItems> unconnecteds,
      List<DrcSummaryResponse.CongestionZone> zones) {
    List<String> hints = new ArrayList<>();

    if (!violations.isEmpty()) {
      double maxShortfall = 0.0;
      for (ClearanceViolation v : violations) {
        double shortfall = (v.expectedClearance - v.actualClearance) / 10000.0;
        if (shortfall > maxShortfall) {
          maxShortfall = shortfall;
        }
      }
      if (maxShortfall > 0.0) {
        hints.add(
            String.format(
                Locale.US,
                "Maximum clearance shortfall is %.3f mm. Consider reducing trace width or clearance class threshold if manufacturing constraints permit.",
                maxShortfall));
      }
    }

    if (!zones.isEmpty()) {
      hints.add(
          String.format(
              Locale.US,
              "Detected %d congested hotspot zone(s). Increasing pin escape distance or spreading component pads in these areas may resolve routing conflicts.",
              zones.size()));
    }

    if (!unconnecteds.isEmpty()) {
      long danglingCount =
          unconnecteds.stream()
              .filter(u -> "track_dangling".equals(u.type) || "via_dangling".equals(u.type))
              .count();
      if (danglingCount > 0) {
        hints.add(
            danglingCount
                + " dangling stub(s) detected. Running an optimizer cleanup pass will prune unneeded stubs.");
      }
      long incompleteNetCount = unconnecteds.size() - danglingCount;
      if (incompleteNetCount > 0) {
        hints.add(
            incompleteNetCount
                + " unrouted net connection(s) remain. Verify layer count or allow additional routing passes (-mp / maxPasses).");
      }
    }

    if (hints.isEmpty()) {
      hints.add("All design rules satisfied. Board is DRC clean.");
    }

    return hints;
  }
}
