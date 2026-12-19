package app.freerouting.core.scoring;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ComponentOutline;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.constants.Constants;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Line;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.FileFormat;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.Net;
import app.freerouting.rules.ViaKind;
import app.freerouting.settings.OptimizerScoreSettings;
import app.freerouting.settings.RouterScoreSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.RoutingCostSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.TextManager;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Statistics of a board. */
public class BoardStatistics implements Serializable {

  @SerializedName("host")
  public String host;

  @SerializedName("unit")
  public String unit;

  @SerializedName("board")
  public BoardStatisticsBoard board = new BoardStatisticsBoard();

  @SerializedName("layers")
  public BoardStatisticsLayers layers = new BoardStatisticsLayers();

  @SerializedName("items")
  public BoardStatisticsItems items = new BoardStatisticsItems();

  @SerializedName("components")
  public BoardStatisticsComponents components = new BoardStatisticsComponents();

  @SerializedName("pads")
  public BoardStatisticsPads pads = new BoardStatisticsPads();

  @SerializedName("nets")
  public BoardStatisticsNets nets = new BoardStatisticsNets();

  @SerializedName("connections")
  public BoardStatisticsConnections connections = new BoardStatisticsConnections();

  @SerializedName("traces")
  public BoardStatisticsTraces traces = new BoardStatisticsTraces();

  @SerializedName("bends")
  public BoardStatisticsBends bends = new BoardStatisticsBends();

  @SerializedName("vias")
  public BoardStatisticsVias vias = new BoardStatisticsVias();

  @SerializedName("clearance_violations")
  public BoardStatisticsClearanceViolations clearanceViolations =
      new BoardStatisticsClearanceViolations();

  @SerializedName("difficulty")
  public BoardStatisticsDifficulty difficulty = new BoardStatisticsDifficulty();

  @SerializedName("bounds")
  public BoardStatisticsBounds bounds = new BoardStatisticsBounds();

  @SerializedName("fanout")
  public BoardStatisticsFanout fanout = new BoardStatisticsFanout();

  @SerializedName("unrouted_net_failures")
  @Schema(
      name = "unrouted_net_failures",
      description =
          "Structured failure reasons for currently unrouted nets, ordered deterministically by"
              + " net name; omitted when all nets are routed or no failure reasons are recorded")
  public List<UnroutedNetFailure> unroutedNetFailures;

  /** Creates empty board statistics. */
  public BoardStatistics() {}

  /** Creates a new BoardFileStatistics object from a RoutingBoard object. */
  public BoardStatistics(BasicBoard board) {
    this(board, null, true);
  }

  public BoardStatistics(BasicBoard board, boolean buriedViasAllowed) {
    this(board, true, buriedViasAllowed);
  }

  public BoardStatistics(BasicBoard board, boolean blindViasAllowed, boolean buriedViasAllowed) {
    this(board, null, true, true, blindViasAllowed, buriedViasAllowed, true);
  }

  public BoardStatistics(
      BasicBoard board,
      boolean blindViasAllowed,
      boolean buriedViasAllowed,
      boolean microviasAllowed) {
    this(board, null, true, true, blindViasAllowed, buriedViasAllowed, microviasAllowed);
  }

  /**
   * Creates a new BoardFileStatistics object from a RoutingBoard object and defines the preferred
   * unit for the statistics.
   */
  public BoardStatistics(BasicBoard board, Unit unit) {
    this(board, unit, true);
  }

  /**
   * Creates a new BoardFileStatistics object from a RoutingBoard object, defines the preferred
   * unit, and allows skipping the clearance checks.
   */
  public BoardStatistics(BasicBoard board, Unit unit, boolean includeClearanceViolations) {
    this(board, unit, includeClearanceViolations, true);
  }

  /**
   * Creates board statistics with optional clearance and connection (incomplete) analysis.
   *
   * @param includeConnections when {@code false}, skips {@code calculateAllIncompletes()} — use
   *     when a {@code RatsNest} will be created immediately after load
   */
  public BoardStatistics(
      BasicBoard board, Unit unit, boolean includeClearanceViolations, boolean includeConnections) {
    this(board, unit, includeClearanceViolations, includeConnections, true, true, true);
  }

  public BoardStatistics(
      BasicBoard board,
      Unit unit,
      boolean includeClearanceViolations,
      boolean includeConnections,
      boolean blindViasAllowed,
      boolean buriedViasAllowed) {
    this(
        board,
        unit,
        includeClearanceViolations,
        includeConnections,
        blindViasAllowed,
        buriedViasAllowed,
        true);
  }

  public BoardStatistics(
      BasicBoard board,
      Unit unit,
      boolean includeClearanceViolations,
      boolean includeConnections,
      boolean blindViasAllowed,
      boolean buriedViasAllowed,
      boolean microviasAllowed) {
    if (board != null && includeClearanceViolations) {
      board.awaitPostLoad();
    }
    final var bb = board.getBoundingBox();

    this.host =
        board.communication.specctraParserInfo.hostCad
            + ","
            + board.communication.specctraParserInfo.hostVersion;
    if ((host == null) || host.isEmpty()) {
      this.host = "Freerouting," + Constants.FREEROUTING_VERSION;
    }
    this.host = TextManager.unescapeUnicode(this.host);

    this.unit = board.communication.unit.toString();

    // Board
    this.board.boundingBox =
        new BoardStatisticsRectangle(
            (float) bb.ll.x,
            (float) bb.ll.y,
            (float) (bb.ur.x - bb.ll.x),
            (float) (bb.ur.y - bb.ll.y));
    this.board.size =
        new BoardStatisticsRectangle(
            0,
            0,
            Math.abs((float) board.getBoundingBox().ll.x - (float) board.getBoundingBox().ur.x),
            Math.abs((float) board.getBoundingBox().ll.y - (float) board.getBoundingBox().ur.y));

    // Layers
    this.layers.totalCount = board.getLayerCount();
    this.layers.signalCount = board.layerStructure.signalLayerCount();

    // Items
    this.items.totalCount = 0;
    this.items.traceCount = 0;
    this.items.viaCount = 0;
    this.items.conductionAreaCount = 0;
    this.items.drillItemCount = 0;
    this.items.pinCount = 0;
    this.items.componentOutlineCount = 0;
    this.items.otherCount = 0;
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) board.itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      this.items.totalCount++;
      if (currentItem instanceof Trace) {
        this.items.traceCount++;
      } else if (currentItem instanceof Via) {
        this.items.viaCount++;
      } else if (currentItem instanceof ConductionArea) {
        this.items.conductionAreaCount++;
      } else if (currentItem instanceof Pin) {
        this.items.pinCount++;
      } else if (currentItem instanceof DrillItem) {
        this.items.drillItemCount++;
      } else if (currentItem instanceof ComponentOutline) {
        this.items.componentOutlineCount++;
      } else {
        this.items.otherCount++;
      }
    }

    // Components
    this.components.totalCount = board.components.count();

    // Pads
    this.pads.totalCount = board.getPinCount();

    // Nets
    this.nets.totalCount = board.rules.nets.maxNetNumber();
    this.nets.classCount = board.rules.netClasses.count();

    // Traces
    this.traces.totalCount = board.getTraces().size();
    this.traces.totalLength =
        (float) board.getTraces().stream().mapToDouble(Trace::getLength).sum();
    // Normalise trace length to millimetres so that calculateScore() uses a
    // physically meaningful cost regardless of DSN coordinate resolution.
    // Raw board units vary wildly: KiCad exports at 1e-6 mm/unit (1 nm), while
    // EAGLE/Benchmark DSNs use ~0.1 µm/unit.  Without normalisation the trace-cost
    // term in getNormalizedScore() is thousands of times larger than
    // maxConnections * unroutedNetPenalty for high-resolution boards, forcing the
    // score to 0 even for a perfectly-routed, zero-violation layout.
    double boardUnitToMmFactor =
        Unit.scale(1.0, board.communication.unit, Unit.MM)
            / (board.communication.resolution > 0 ? board.communication.resolution : 1);
    double boardUnitToUmFactor =
        Unit.scale(1.0, board.communication.unit, Unit.UM)
            / (board.communication.resolution > 0 ? board.communication.resolution : 1);
    this.board.areaCm2 =
        (float)
            (this.board.size.width
                * boardUnitToMmFactor
                * this.board.size.height
                * boardUnitToMmFactor
                / 100.0);
    this.difficulty.pinCount = this.items.pinCount;
    this.difficulty.signalLayerCount = this.layers.signalCount;
    this.difficulty.complexityC =
        Math.max(1, this.difficulty.pinCount * this.difficulty.signalLayerCount);
    this.difficulty.boardAreaCm2 = this.board.areaCm2;
    // D is the scoring size scale, not an ETA. It equals C so via/bend/DRC
    // penalties stay comparable across small and large boards.
    this.difficulty.difficultyD = (float) this.difficulty.complexityC;
    this.bounds =
        BoardStatisticsBoundsCalculator.calculate(
            board, blindViasAllowed, buriedViasAllowed, microviasAllowed);
    this.traces.totalLengthMm = (float) (this.traces.totalLength * boardUnitToMmFactor);
    if (this.traces.totalCount > 0) {
      this.traces.averageLength = this.traces.totalLength / this.traces.totalCount;
    } else {
      this.traces.averageLength = 0.0f;
    }
    this.traces.totalSegmentCount = 0;
    this.traces.totalHorizontalLength = 0.0f;
    this.traces.totalVerticalLength = 0.0f;
    this.traces.totalAngledLength = 0.0f;
    for (Trace trace : board.getTraces()) {
      // Calculate segments for this trace
      if (trace instanceof PolylineTrace polylineTrace) {
        Polyline polyline = polylineTrace.polyline();
        int cornerCount = polyline.cornerCount();
        // Number of segments is cornerCount - 1
        if (cornerCount > 1) {
          this.traces.totalSegmentCount += cornerCount - 1;
        }

        for (Line line : polyline.lines) {
          FloatPoint a = line.a.toFloat();
          FloatPoint b = line.b.toFloat();
          float length = (float) Math.sqrt(Math.pow(a.x - b.x, 2) + Math.pow(a.y - b.y, 2));

          if (a.x == b.x) {
            this.traces.totalVerticalLength += length;
          } else if (a.y == b.y) {
            this.traces.totalHorizontalLength += length;
          } else {
            this.traces.totalAngledLength += length;
          }
        }
      }
    }

    this.traces.totalWeightedLength = 0.0f;
    int defaultClearanceClass = BoardRules.defaultClearanceClass();
    Iterator<UndoableObjects.UndoableObjectNode> it2 = board.itemList.startReadObject();
    for (; ; ) {
      UndoableObjects.Storable currentItem = board.itemList.readObject(it2);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof Trace currentTrace) {
        FixedState fixedState = currentTrace.getFixedState();
        if (fixedState == FixedState.UNFIXED || fixedState == FixedState.SHOVE_FIXED) {
          double weightedTraceLength =
              currentTrace.getLength()
                  * (currentTrace.getHalfWidth()
                      + board.clearanceValue(
                          currentTrace.clearanceClassIndex(),
                          defaultClearanceClass,
                          currentTrace.getLayer()));
          if (fixedState == FixedState.SHOVE_FIXED) {
            // to produce less violations with pin exit directions.
            weightedTraceLength /= 2;
          }
          this.traces.totalWeightedLength += (float) weightedTraceLength;
        }
      }
    }

    // Connections
    if (includeConnections) {
      app.freerouting.drc.NetRoutingLedger ledger = board.routingLedger();
      this.connections.maximumCount = ledger.maximumConnections();
      this.connections.incompleteCount = ledger.incompleteCount();
      this.unroutedNetFailures = extractUnroutedNetFailures(board, ledger);
    }

    // Bends
    this.bends.totalCount = 0;
    this.bends.ninetyDegreeCount = 0;
    this.bends.fortyFiveDegreeCount = 0;
    this.bends.otherAngleCount = 0;
    for (Trace trace : board.getTraces()) {
      if (trace instanceof PolylineTrace polylineTrace) {
        // Polyline traces can have bends between consecutive line segments
        Polyline polyline = polylineTrace.polyline();
        int cornerCount = polyline.cornerCount();

        // We have (cornerCount - 2) internal corners, each representing a potential
        // bend
        if (cornerCount >= 3) {
          // Count all internal corners as bends
          int bendsInTrace = cornerCount - 2;
          this.bends.totalCount += bendsInTrace;

          // Now classify each bend by angle
          for (int i = 1; i < cornerCount - 1; i++) {
            FloatPoint prev = polyline.corner(i - 1).toFloat();
            FloatPoint current = polyline.corner(i).toFloat();
            FloatPoint next = polyline.corner(i + 1).toFloat();

            // Calculate vectors for the two segments
            double dx1 = current.x - prev.x;
            double dy1 = current.y - prev.y;
            double dx2 = next.x - current.x;
            double dy2 = next.y - current.y;

            // Calculate the angle between the two segments
            double angle = Math.abs(Math.toDegrees(Math.atan2(dy2, dx2) - Math.atan2(dy1, dx1)));
            // Normalize the angle to [0, 180]
            angle = Math.min(angle, 360 - angle);
            angle = angle > 180 ? 360 - angle : angle;

            // Classify the bend - use a small tolerance for comparison
            if (Math.abs(angle - 90) < 1) {
              this.bends.ninetyDegreeCount++;
            } else if (Math.abs(angle - 45) < 1 || Math.abs(angle - 135) < 1) {
              this.bends.fortyFiveDegreeCount++;
            } else {
              this.bends.otherAngleCount++;
            }
          }
        }
      }
    }

    // Vias
    this.vias.totalCount = board.getViaCount();
    this.vias.throughHoleCount = 0;
    this.vias.blindCount = 0;
    this.vias.buriedCount = 0;
    this.vias.microviaCount = 0;
    for (Via via : board.getVias()) {
      ViaKind kind =
          via.getPadstack() != null
              ? ViaKind.classify(via.getPadstack())
              : ViaKind.classify(via.firstLayer(), via.lastLayer(), this.layers.totalCount);
      switch (kind) {
        case THROUGH_HOLE -> this.vias.throughHoleCount++;
        case BLIND -> this.vias.blindCount++;
        case BURIED -> this.vias.buriedCount++;
        case MICROVIA -> this.vias.microviaCount++;
      }
    }

    if (includeClearanceViolations) {
      var clearanceDrc = new app.freerouting.drc.DesignRulesChecker(board, null);
      java.util.Collection<app.freerouting.drc.ClearanceViolation> violationsList =
          clearanceDrc.getAllClearanceViolations();
      this.clearanceViolations.totalCount = violationsList.size();
      if (!violationsList.isEmpty()) {
        double minViolation = Double.MAX_VALUE;
        double maxViolation = 0.0;
        double sumViolation = 0.0;
        for (app.freerouting.drc.ClearanceViolation cv : violationsList) {
          double shortfallUm = shortfallUm(cv, boardUnitToUmFactor);
          minViolation = Math.min(minViolation, shortfallUm);
          maxViolation = Math.max(maxViolation, shortfallUm);
          sumViolation += shortfallUm;
        }
        this.clearanceViolations.totalViolationUm = sumViolation;
        this.clearanceViolations.minViolationUm = minViolation;
        this.clearanceViolations.maxViolationUm = maxViolation;
        this.clearanceViolations.avgViolationUm = sumViolation / violationsList.size();
      } else {
        this.clearanceViolations.totalViolationUm = 0.0;
        this.clearanceViolations.minViolationUm = 0.0;
        this.clearanceViolations.maxViolationUm = 0.0;
        this.clearanceViolations.avgViolationUm = 0.0;
      }
      this.clearanceViolations.preExistingCount = board.preExistingClearanceViolationsCount;
      int unfixable = 0;
      double fixableViolationUm = 0.0;
      for (app.freerouting.drc.ClearanceViolation cv : violationsList) {
        if (cv.isUnfixable()) {
          unfixable++;
        } else {
          fixableViolationUm += shortfallUm(cv, boardUnitToUmFactor);
        }
      }
      this.clearanceViolations.unfixableCount = unfixable;
      this.clearanceViolations.fixableViolationUm = fixableViolationUm;
      this.clearanceViolations.newOrChangedCount =
          board.clearanceBaseline != null
              ? board.clearanceBaseline.countNewOrChanged(violationsList)
              : null;
      this.clearanceViolations.routerIntroducedCount =
          Math.max(
              0, this.clearanceViolations.totalCount - board.preExistingClearanceViolationsCount);
    } else {
      this.clearanceViolations.totalCount = 0;
      this.clearanceViolations.preExistingCount = 0;
      this.clearanceViolations.unfixableCount = 0;
      this.clearanceViolations.newOrChangedCount = 0;
      this.clearanceViolations.routerIntroducedCount = 0;
      this.clearanceViolations.totalViolationUm = 0.0;
      this.clearanceViolations.fixableViolationUm = 0.0;
      this.clearanceViolations.minViolationUm = 0.0;
      this.clearanceViolations.maxViolationUm = 0.0;
      this.clearanceViolations.avgViolationUm = 0.0;
    }

    // Convert all length values from board.communication.unit to the preferred unit
    if (unit == null) {
      unit = Unit.MM;
    }

    if (unit != board.communication.unit) {
      // convert all length values to the preferred unit
      Unit fromUnit = board.communication.unit;
      Unit toUnit = unit;
      this.unit = unit.toString();

      // Board
      this.board.boundingBox =
          new BoardStatisticsRectangle(
              (float) Unit.scale(this.board.boundingBox.x, fromUnit, toUnit),
              (float) Unit.scale(this.board.boundingBox.y, fromUnit, toUnit),
              (float) Unit.scale(this.board.boundingBox.width, fromUnit, toUnit),
              (float) Unit.scale(this.board.boundingBox.height, fromUnit, toUnit));
      this.board.size =
          new BoardStatisticsRectangle(
              0,
              0,
              (float) Unit.scale(this.board.size.width, fromUnit, toUnit),
              (float) Unit.scale(this.board.size.height, fromUnit, toUnit));

      // Traces
      this.traces.totalLength = (float) Unit.scale(this.traces.totalLength, fromUnit, toUnit);
      this.traces.totalWeightedLength =
          (float) Unit.scale(this.traces.totalWeightedLength, fromUnit, toUnit);
      this.traces.averageLength = (float) Unit.scale(this.traces.averageLength, fromUnit, toUnit);
      this.traces.totalHorizontalLength =
          (float) Unit.scale(this.traces.totalHorizontalLength, fromUnit, toUnit);
      this.traces.totalVerticalLength =
          (float) Unit.scale(this.traces.totalVerticalLength, fromUnit, toUnit);
      this.traces.totalAngledLength =
          (float) Unit.scale(this.traces.totalAngledLength, fromUnit, toUnit);
    }

    // Calculate fanout statistics
    java.util.Collection<Pin> smdPins = board.getSmdPins();
    int total = 0;
    int escaped = 0;
    int alreadyConnected = 0;
    // The pins of a net walk the same items: query the contacts of each item, and the connectable
    // items of each net, once for all pins.
    Map<Item, Collection<Item>> contacts = new HashMap<>();
    Map<Integer, Collection<Item>> connectableItems = new HashMap<>();
    for (Pin pin : smdPins) {
      if (pin.netCount() > 0) {
        total++;
        int netNumber = pin.getNetNumber(0);
        boolean connected =
            netNumber > 0
                ? isConnectedToWholeNet(board, pin, netNumber, contacts, connectableItems)
                : pin.getUnconnectedSet(netNumber).isEmpty();
        if (connected) {
          alreadyConnected++;
        }
        if (isPinEscaped(pin)) {
          escaped++;
        }
      }
    }
    this.fanout.totalSmdPins = total;
    this.fanout.pinsToEscape = total - alreadyConnected;
    this.fanout.escapedCount = escaped;
  }

  /**
   * Creates a new BoardFileStatistics object from a file. This method should be used only if the
   * board object is not available, because the board object based method is more detailed.
   *
   * @param data Binary data of the file.
   * @param format Format of the file. Only SES and DSN formats are supported at the moment.
   */
  public BoardStatistics(byte[] data, FileFormat format) {
    if (data == null || format == null) {
      return;
    }
    // set the statistical data based on the file content
    if (format == FileFormat.SES) {
      // read the content as text
      String content = new String(data, StandardCharsets.UTF_8);

      // to get the affected layers, we need to all "(path {layer}" occurrences, and
      // count the different layers
      // find all occurrences of "(path " substring, and collect these lines in to a
      // list
      String[] lines = content.split("\\(path ");

      // create a list to store the layer names
      List<String> layers = new ArrayList<>();
      // iterate over the lines
      for (int i = 0; i < lines.length; i++) {
        String line = lines[i];
        String[] words = line.split(" ");

        if ((i > 0) && (words.length >= 2)) {
          // get the layer name
          String layer = words[0];
          // add the layer name to the list
          if (!layers.contains(layer)) {
            layers.add(layer);
          }
        }
      }

      // get the number of components and nets in the SES file
      this.layers.totalCount = layers.size();
      this.components.totalCount = countOccurrences(content, "(component");
      this.nets.totalCount = countOccurrences(content, "(net");
      this.traces.totalCount = countOccurrences(content, "(wire");
      this.vias.totalCount = countOccurrences(content, "(via");
    } else if (format == FileFormat.DSN) {
      // read the content as text
      String content = new String(data, StandardCharsets.UTF_8);
      // extract the host from the DSN file without splitting the whole content by lines
      String hostCad = null;
      String hostVersion = null;
      int parserIndex = content.indexOf("(parser");
      if (parserIndex != -1) {
        int searchLimit = content.indexOf(")", parserIndex);
        if (searchLimit == -1) {
          searchLimit = Math.min(content.length(), parserIndex + 1000);
        } else {
          searchLimit = Math.min(content.length(), searchLimit + 1);
        }
        String parserScope = content.substring(parserIndex, searchLimit);
        int hcIdx = parserScope.indexOf("(hostCad");
        if (hcIdx != -1) {
          int hcEnd = parserScope.indexOf(")", hcIdx);
          if (hcEnd != -1) {
            String val = parserScope.substring(hcIdx + 9, hcEnd).trim();
            hostCad = TextManager.removeQuotes(val);
          }
        }
        int hvIdx = parserScope.indexOf("(hostVersion");
        if (hvIdx != -1) {
          int hvEnd = parserScope.indexOf(")", hvIdx);
          if (hvEnd != -1) {
            String val = parserScope.substring(hvIdx + 13, hvEnd).trim();
            hostVersion = TextManager.removeQuotes(val);
          }
        }
      }

      if ((hostCad != null) && (hostVersion != null)) {
        this.host = hostCad + "," + hostVersion;
      } else if (hostCad != null) {
        this.host = hostCad;
      }

      // get the number of layers and nets in the DSN file
      this.layers.totalCount = countOccurrences(content, "(layer");
      this.components.totalCount = countOccurrences(content, "(component");
      this.nets.classCount = countOccurrences(content, "(class");
      this.nets.totalCount = countOccurrences(content, "(net");
      this.traces.totalCount = countOccurrences(content, "(wire");
      this.vias.totalCount = countOccurrences(content, "(via");
    } else if (format == FileFormat.KICAD_DESIGN_JSON) {
      try {
        String content = new String(data, StandardCharsets.UTF_8);
        com.google.gson.JsonObject json =
            GsonProvider.GSON.fromJson(content, com.google.gson.JsonObject.class);
        if (json != null) {
          if (json.has("layers")) {
            this.layers.totalCount = json.getAsJsonArray("layers").size();
          }
          if (json.has("components")) {
            this.components.totalCount = json.getAsJsonArray("components").size();
          }
          if (json.has("netClasses")) {
            this.nets.classCount = json.getAsJsonArray("netClasses").size();
          }
          if (json.has("nets")) {
            this.nets.totalCount = json.getAsJsonArray("nets").size();
          }
          if (json.has("traces")) {
            this.traces.totalCount = json.getAsJsonArray("traces").size();
          }
          if (json.has("vias")) {
            this.vias.totalCount = json.getAsJsonArray("vias").size();
          }
          if (json.has("designName")) {
            this.host = "KiCad JSON," + json.get("designName").getAsString();
          }
        }
      } catch (Exception e) {
        FRLogger.error("Failed to parse JSON statistics: " + e.getMessage(), e);
      }
    }
  }

  /**
   * Same as {@code pin.getUnconnectedSet(netNumber).isEmpty()} for netNumber {@literal >} 0: the
   * items reached from pin through normal contacts of the net include every connectable item of the
   * net. contacts and connectableItems keep what earlier calls queried, the board unchanged.
   */
  private static boolean isConnectedToWholeNet(
      BasicBoard board,
      Pin pin,
      int netNumber,
      Map<Item, Collection<Item>> contacts,
      Map<Integer, Collection<Item>> connectableItems) {
    if (!pin.containsNet(netNumber)) {
      return true;
    }
    Set<Item> connected = new TreeSet<>();
    connected.add(pin);
    ArrayDeque<Item> toExpand = new ArrayDeque<>();
    toExpand.push(pin);
    while (!toExpand.isEmpty()) {
      Collection<Item> itemContacts =
          contacts.computeIfAbsent(toExpand.pop(), Item::getNormalContacts);
      if (itemContacts == null) {
        continue;
      }
      for (Item contact : itemContacts) {
        if (contact.containsNet(netNumber) && connected.add(contact)) {
          toExpand.push(contact);
        }
      }
    }
    return connected.containsAll(
        connectableItems.computeIfAbsent(netNumber, board::getConnectableItems));
  }

  /** Returns whether a pin has a valid trace or via escape. */
  public static boolean isPinEscaped(Pin pin) {
    java.util.Set<Item> contacts = pin.getNormalContacts();
    for (Item contact : contacts) {
      if (contact instanceof Trace trace) {
        if (trace.clearanceViolations().isEmpty()) {
          return true;
        }
      } else if (contact instanceof Via via) {
        if (via.clearanceViolations().isEmpty()) {
          java.util.Set<Item> viaContacts = via.getNormalContacts();
          for (Item viaContact : viaContacts) {
            if (viaContact instanceof Trace || viaContact instanceof ConductionArea) {
              return true;
            }
          }
        }
      } else if (contact instanceof ConductionArea ca) {
        if (!ca.isFractured()) {
          return true;
        }
      }
    }
    return false;
  }

  private static double shortfallUm(
      app.freerouting.drc.ClearanceViolation violation, double boardUnitToUmFactor) {
    return Math.max(0.0, violation.expectedClearance - violation.actualClearance)
        * boardUnitToUmFactor;
  }

  private static int countOccurrences(String text, String target) {
    int count = 0;
    int index = 0;
    while ((index = text.indexOf(target, index)) != -1) {
      count++;
      index += target.length();
    }
    return count;
  }

  /**
   * Extracts a deterministically sorted list of structured failure summaries for nets that are
   * currently unrouted on {@code board} and have a recorded {@link FailureReason}.
   *
   * @return a non-empty list ordered by {@code netName}, or {@code null} when there are no
   *     currently unrouted nets with recorded failures
   */
  public static List<UnroutedNetFailure> extractUnroutedNetFailures(BasicBoard board) {
    if (board == null) {
      return null;
    }
    return extractUnroutedNetFailures(board, board.routingLedger());
  }

  private static List<UnroutedNetFailure> extractUnroutedNetFailures(
      BasicBoard board, app.freerouting.drc.NetRoutingLedger ledger) {
    if (!(board instanceof RoutingBoard routingBoard)
        || routingBoard.failureLog == null
        || board.rules == null
        || board.rules.nets == null
        || ledger == null) {
      return null;
    }
    Map<String, FailureReason> netFailureReasons = routingBoard.failureLog.getNetFailureReasons();
    if (netFailureReasons.isEmpty() || ledger.incompleteCount() == 0) {
      return null;
    }
    Set<Integer> incompleteNetNumbers = ledger.incompleteNetNumbers();
    if (incompleteNetNumbers.isEmpty()) {
      return null;
    }
    Map<String, FailureReason> unroutedReasonsByName = new TreeMap<>();
    for (int netNumber : incompleteNetNumbers) {
      Net net = board.rules.nets.get(netNumber);
      if (net == null || net.name == null) {
        continue;
      }
      FailureReason reason = netFailureReasons.get(net.name);
      if (reason != null) {
        unroutedReasonsByName.put(net.name, reason);
      }
    }
    if (unroutedReasonsByName.isEmpty()) {
      return null;
    }
    List<UnroutedNetFailure> failures = new ArrayList<>(unroutedReasonsByName.size());
    for (Map.Entry<String, FailureReason> entry : unroutedReasonsByName.entrySet()) {
      failures.add(UnroutedNetFailure.fromFailureReason(entry.getKey(), entry.getValue()));
    }
    return failures;
  }

  /** Returns a JSON representation of this object. */
  public String toString() {
    return GsonProvider.GSON.toJson(this);
  }

  /**
   * Calculates the score/cost of the board based on the given scoring settings. Higher score means
   * better board.
   */
  public float calculateScore(RoutingCostSettings scoringSettings) {
    float maximumScore = getMaximumScore(scoringSettings);
    float penalties =
        this.connections.incompleteCount * scoringSettings.unroutedNetPenalty
            + this.clearanceViolations.fixableCount() * scoringSettings.clearanceViolationPenalty
            + this.bends.totalCount * scoringSettings.bendPenalty;
    // Use the mm-normalised trace length so that the trace-cost term is comparable
    // to the unroutedNetPenalty regardless of the DSN internal coordinate resolution.
    // totalLength is in raw board units which vary wildly between DSN files
    // (e.g. 1 nm for KiCad at resolution 1e6, vs 0.1 µm for EAGLE/benchmark boards),
    // and would make the score collapse to 0 for high-resolution KiCad exports.
    float traceLengthForCost =
        this.traces.totalLengthMm != null ? this.traces.totalLengthMm : this.traces.totalLength;
    int blindCount = this.vias.blindCount != null ? this.vias.blindCount : 0;
    float blindViaDifferential =
        (scoringSettings.blindViaCosts != null && blindCount > 0)
            ? blindCount * (scoringSettings.blindViaCosts - scoringSettings.viaCosts)
            : 0f;
    int buriedCount = this.vias.buriedCount != null ? this.vias.buriedCount : 0;
    float buriedViaDifferential =
        (scoringSettings.buriedViaCosts != null && buriedCount > 0)
            ? buriedCount * (scoringSettings.buriedViaCosts - scoringSettings.viaCosts)
            : 0f;
    int microviaCount = this.vias.microviaCount != null ? this.vias.microviaCount : 0;
    float microviaDifferential =
        (scoringSettings.microviaCosts != null && microviaCount > 0)
            ? microviaCount * (scoringSettings.microviaCosts - scoringSettings.viaCosts)
            : 0f;
    float costs =
        (float)
            (traceLengthForCost * scoringSettings.defaultPreferredDirectionTraceCost
                + this.vias.totalCount * scoringSettings.viaCosts
                + blindViaDifferential
                + buriedViaDifferential
                + microviaDifferential);

    return maximumScore - penalties - costs;
  }

  /** Returns the maximum score for the supplied scoring settings. */
  public float getMaximumScore(RoutingCostSettings scoringSettings) {
    return this.connections.maximumCount * scoringSettings.unroutedNetPenalty;
  }

  /** Returns the legacy score normalized to a range from zero to one thousand. */
  private float getLegacyNormalizedScore(RoutingCostSettings scoringSettings) {
    float maximumScore = getMaximumScore(scoringSettings);
    if (maximumScore <= 0f) {
      // Guard against division by zero and negative maximum scores (e.g. boards with no
      // connections, or boards where all nets are single-pin nets). Return 0 so that the
      // score is a defined value and comparisons like "score > threshold" work predictably.
      // This also prevents NaN propagation which could silently break stagnation detection
      // (NaN comparisons always return false, causing stagnation counters to never advance).
      return 0f;
    }
    return Math.max(0, calculateScore(scoringSettings) / maximumScore) * 1000;
  }

  /** Returns the router score normalized to a range from zero to one thousand. */
  public float getRouterScore(RoutingCostSettings scoringSettings) {
    return getLegacyNormalizedScore(scoringSettings);
  }

  /** Returns the configured router score normalized to a range from zero to one thousand. */
  public float getRouterScore(RouterSettings routerSettings) {
    if (routerSettings == null
        || routerSettings.routerScoring == null
        || routerSettings.routerScoring.version
            != app.freerouting.settings.RouterScoringVersion.V2_CONTINUOUS) {
      return getLegacyNormalizedScore(legacyScoringOrDefault(routerSettings));
    }
    return getV2RouterScore(routerSettings.routerScoring);
  }

  private float getV2RouterScore(RouterScoreSettings settings) {
    ensureDifficulty();
    double difficulty =
        this.difficulty.difficultyD != null ? Math.max(1.0, this.difficulty.difficultyD) : 1.0;
    double connections =
        this.connections.maximumCount != null ? Math.max(0, this.connections.maximumCount) : 0;
    double incomplete =
        this.connections.incompleteCount != null
            ? Math.max(0, this.connections.incompleteCount)
            : 0;
    double violationCount = this.clearanceViolations.fixableCount();
    double violationDepth = this.clearanceViolations.fixableShortfallUm();
    double split =
        Math.min(1.0, Math.max(0.0, valueOrDefault(settings.unroutedFreeFraction, 0.5f)));
    double firstHalfWeight = valueOrDefault(settings.unroutedFirstHalfWeight, 1000.0f / 3.0f);
    double secondHalfWeight = valueOrDefault(settings.unroutedSecondHalfWeight, 2000.0f / 3.0f);
    double openFraction = connections > 0 ? incomplete / connections : 0.0;
    double firstHalfOpen;
    double secondHalfOpen;
    if (connections <= 0) {
      firstHalfOpen = 0.0;
      secondHalfOpen = 0.0;
    } else if (split <= 0.0) {
      firstHalfOpen = 0.0;
      secondHalfOpen = openFraction;
    } else if (split >= 1.0) {
      firstHalfOpen = openFraction;
      secondHalfOpen = 0.0;
    } else {
      firstHalfOpen = Math.min(1.0, Math.max(0.0, (openFraction - split) / (1.0 - split)));
      secondHalfOpen = Math.min(1.0, openFraction / split);
    }
    double unroutedPenalty = firstHalfWeight * firstHalfOpen + secondHalfWeight * secondHalfOpen;
    double drcPenalty =
        valueOrDefault(settings.clearanceViolationCountWeight, 25.0f) * violationCount / difficulty;
    double depthScale =
        Math.max(1.0, valueOrDefault(settings.clearanceViolationDepthScale, 1000.0f));
    drcPenalty +=
        valueOrDefault(settings.clearanceViolationDepthWeight, 300.0f)
            * violationDepth
            / depthScale
            / difficulty;
    return (float) Math.max(0.0, 1000.0 - unroutedPenalty - drcPenalty);
  }

  /**
   * Ensures that difficulty metrics (pin count, signal layer count, complexity C, and difficulty D)
   * are computed.
   */
  public void ensureDifficulty() {
    if (this.difficulty == null) {
      this.difficulty = new BoardStatisticsDifficulty();
    }
    if (this.difficulty.difficultyD != null) {
      return;
    }
    if (this.difficulty.pinCount == null || this.difficulty.pinCount <= 0) {
      if (this.items != null && this.items.pinCount != null && this.items.pinCount > 0) {
        this.difficulty.pinCount = this.items.pinCount;
      } else if (this.pads != null && this.pads.totalCount != null && this.pads.totalCount > 0) {
        this.difficulty.pinCount = this.pads.totalCount;
      } else {
        this.difficulty.pinCount = 0;
      }
    }
    if (this.difficulty.signalLayerCount == null || this.difficulty.signalLayerCount <= 0) {
      if (this.layers != null && this.layers.signalCount != null && this.layers.signalCount > 0) {
        this.difficulty.signalLayerCount = this.layers.signalCount;
      } else if (this.layers != null
          && this.layers.totalCount != null
          && this.layers.totalCount > 0) {
        this.difficulty.signalLayerCount = this.layers.totalCount;
      } else {
        this.difficulty.signalLayerCount = 0;
      }
    }
    if (this.difficulty.complexityC == null || this.difficulty.complexityC <= 0) {
      int pins = this.difficulty.pinCount != null ? this.difficulty.pinCount : 0;
      int layers = this.difficulty.signalLayerCount != null ? this.difficulty.signalLayerCount : 0;
      this.difficulty.complexityC = Math.max(1, pins * layers);
    }
    if (this.difficulty.difficultyD == null) {
      this.difficulty.difficultyD = (float) this.difficulty.complexityC;
    }
  }

  private static RoutingCostSettings legacyScoringOrDefault(RouterSettings routerSettings) {
    if (routerSettings != null && routerSettings.scoring != null) {
      return routerSettings.scoring;
    }
    return new DefaultSettings().getSettings().scoring;
  }

  private static float valueOrDefault(Float value, float defaultValue) {
    return value != null ? value : defaultValue;
  }

  /** Returns the legacy optimizer score normalized to a range from zero to one thousand. */
  public float getOptimizerScore(RoutingCostSettings scoringSettings) {
    return getLegacyNormalizedScore(scoringSettings);
  }

  /** Returns the configured optimizer score normalized to a range from zero to one thousand. */
  public float getOptimizerScore(RouterSettings routerSettings) {
    if (routerSettings != null
        && routerSettings.optimizerScoring != null
        && routerSettings.optimizerScoring.version
            == app.freerouting.settings.OptimizerScoringVersion.V2_LOWER_BOUND) {
      return getV2OptimizerScore(routerSettings.optimizerScoring);
    }
    return getLegacyNormalizedScore(legacyScoringOrDefault(routerSettings));
  }

  /**
   * Returns the configured optimizer score without its floor at zero, used to rank optimizer
   * passes. On dense boards where initial penalty exceeds 1,000, score is negative rather than
   * clamped at 0.
   */
  public float getOptimizerRank(RouterSettings routerSettings) {
    if (routerSettings != null
        && routerSettings.optimizerScoring != null
        && routerSettings.optimizerScoring.version
            == app.freerouting.settings.OptimizerScoringVersion.V2_LOWER_BOUND) {
      return (float) v2OptimizerScoreUnbounded(routerSettings.optimizerScoring);
    }
    return getOptimizerScore(routerSettings);
  }

  /** Calculates the V2 optimizer score from board-only lower bounds and actual route metrics. */
  private float getV2OptimizerScore(OptimizerScoreSettings settings) {
    return (float) Math.max(0.0, v2OptimizerScoreUnbounded(settings));
  }

  /** 1,000 less the V2 optimizer score's penalties; below zero when they outweigh it. */
  private double v2OptimizerScoreUnbounded(OptimizerScoreSettings settings) {
    double difficulty =
        this.difficulty.difficultyD != null ? Math.max(1.0, this.difficulty.difficultyD) : 1.0;
    double minTraceLength =
        this.bounds.minTraceLengthMm != null ? Math.max(0.0, this.bounds.minTraceLengthMm) : 0.0;
    double minViaCount = this.bounds.minViaCount != null ? Math.max(0, this.bounds.minViaCount) : 0;
    double minBendCount =
        this.bounds.minBendCount != null ? Math.max(0, this.bounds.minBendCount) : 0;
    double actualTraceLength =
        this.traces.totalLengthMm != null ? Math.max(0.0, this.traces.totalLengthMm) : 0.0;
    double actualViaCount = this.vias.totalCount != null ? Math.max(0, this.vias.totalCount) : 0;
    double actualBendCount = this.bends.totalCount != null ? Math.max(0, this.bends.totalCount) : 0;
    double lengthFloor = Math.max(0.0, valueOrDefault(settings.lengthFloor, 1.0f));
    double difficultyFloor = Math.max(1.0, valueOrDefault(settings.difficultyScaleFloor, 1.0f));
    double lengthPenalty =
        valueOrDefault(settings.excessWireLengthWeight, 1000.0f)
            * Math.max(0.0, actualTraceLength - minTraceLength)
            / Math.max(minTraceLength, lengthFloor);
    double viaPenalty =
        valueOrDefault(settings.excessViaWeight, 2000.0f)
            * Math.max(0.0, actualViaCount - minViaCount)
            / Math.max(difficulty, difficultyFloor);
    double bendPenalty =
        valueOrDefault(settings.excessBendWeight, 500.0f)
            * Math.max(0.0, actualBendCount - minBendCount)
            / Math.max(difficulty, difficultyFloor);
    return 1000.0 - lengthPenalty - viaPenalty - bendPenalty;
  }

  /**
   * @deprecated Use {@link #getRouterScore(RoutingCostSettings)}.
   */
  @Deprecated
  public float getNormalizedScore(RoutingCostSettings scoringSettings) {
    return getRouterScore(scoringSettings);
  }

  /** Statistics for surface-mount pin fanout. */
  public static class BoardStatisticsFanout implements Serializable {
    @SerializedName("total_smd_pins")
    public int totalSmdPins;

    @SerializedName("pins_to_escape")
    public int pinsToEscape;

    @SerializedName("escaped_count")
    public int escapedCount;
  }

  /** Lightweight metrics for optimizer evaluation without building full {@link BoardStatistics}. */
  public record OptimizerMetrics(int viaCount, float totalLength, float totalWeightedLength) {
    public static OptimizerMetrics of(BasicBoard board) {
      int viaCount = 0;
      float totalLength = 0.0f;
      float totalWeightedLength = 0.0f;
      int defaultClearanceClass = BoardRules.defaultClearanceClass();

      Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
      for (; ; ) {
        UndoableObjects.Storable currentItem = board.itemList.readObject(it);
        if (currentItem == null) {
          break;
        }
        if (currentItem instanceof Via) {
          viaCount++;
        } else if (currentItem instanceof Trace currentTrace) {
          totalLength += (float) currentTrace.getLength();
          FixedState fixedState = currentTrace.getFixedState();
          if (fixedState == FixedState.UNFIXED || fixedState == FixedState.SHOVE_FIXED) {
            double weightedTraceLength =
                currentTrace.getLength()
                    * (currentTrace.getHalfWidth()
                        + board.clearanceValue(
                            currentTrace.clearanceClassIndex(),
                            defaultClearanceClass,
                            currentTrace.getLayer()));
            if (fixedState == FixedState.SHOVE_FIXED) {
              weightedTraceLength /= 2;
            }
            totalWeightedLength += (float) weightedTraceLength;
          }
        }
      }
      Unit unit = board.communication.unit;
      if (unit != null && unit != Unit.MM) {
        totalLength = (float) Unit.scale(totalLength, unit, Unit.MM);
        totalWeightedLength = (float) Unit.scale(totalWeightedLength, unit, Unit.MM);
      }
      return new OptimizerMetrics(viaCount, totalLength, totalWeightedLength);
    }
  }
}
