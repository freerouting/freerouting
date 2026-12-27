package app.freerouting.board.signalintegrity.adapter;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ComponentObstacleArea;
import app.freerouting.board.model.items.ComponentOutline;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.signalintegrity.model.ItemKind;
import app.freerouting.board.signalintegrity.model.LayerSpec;
import app.freerouting.board.signalintegrity.model.LayerStackup;
import app.freerouting.board.signalintegrity.model.SpanRecord;
import app.freerouting.board.signalintegrity.query.BoardPhysicsView;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.query.PourContainment;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Thin read-only Tier 0 adapter over a {@link BasicBoard} and its {@link ShapeSearchTree}.
 *
 * <p><b>Thread-safety contract:</b> Same-layer tree reads delegate to {@link
 * ShapeSearchTree#overlappingTreeEntries}, which acquires {@code readLock()}. However, the compact
 * {@link SpanRecord} and {@link ConductionArea} snapshots are built once at construction; callers
 * must not mutate the underlying {@code BasicBoard} concurrently while querying this adapter.
 * During multi-worker routing, construct one adapter per thread-confined board copy.
 */
public final class BasicBoardPhysicsAdapter implements BoardPhysicsView {

  private static final int[] EMPTY_INT_ARRAY = new int[0];

  private static final Comparator<SpanRecord> DETERMINISTIC_RECORD_ORDER =
      Comparator.comparingInt(SpanRecord::firstLayer)
          .thenComparingInt(SpanRecord::lastLayer)
          .thenComparingInt(SpanRecord::itemId);

  private final BasicBoard board;
  private final ShapeSearchTree tree;
  private final BoardCoordSpace coordSpace;
  private final LayerStackup stackup;
  private final NetGroupingPort netGroupingPort;
  private final SpanRecord[] spanRecords;
  private final SpanRecord[] drillRecords;
  private final List<ConductionArea>[] poursByLayer;
  private final List<TreeEntry> scratchEntries = new ArrayList<>(64);
  private final int[] scratchIgnoreNet = new int[1];

  /** Creates a read-only adapter using the board's {@code differentialPairs} as net groupings. */
  public static BasicBoardPhysicsAdapter fromBoard(BasicBoard board) {
    return fromBoard(board, defaultNetGrouping(board));
  }

  /** Creates a read-only adapter with an externally supplied {@link NetGroupingPort}. */
  public static BasicBoardPhysicsAdapter fromBoard(
      BasicBoard board, NetGroupingPort netGroupingPort) {
    if (board == null) {
      throw new IllegalArgumentException("board must not be null");
    }
    return new BasicBoardPhysicsAdapter(
        board, netGroupingPort != null ? netGroupingPort : NetGroupingPort.NONE);
  }

  @SuppressWarnings("unchecked")
  private BasicBoardPhysicsAdapter(BasicBoard board, NetGroupingPort netGroupingPort) {
    this.board = board;
    this.tree = board.searchTreeManager != null ? board.searchTreeManager.getDefaultTree() : null;
    this.netGroupingPort = netGroupingPort;
    this.coordSpace = buildCoordSpace(board);
    this.stackup = buildStackup(board);

    int layerCount = Math.max(1, board.getLayerCount());
    this.poursByLayer = new List[layerCount];
    for (int l = 0; l < layerCount; l++) {
      this.poursByLayer[l] = new ArrayList<>();
    }

    List<SpanRecord> allRecords = new ArrayList<>();
    List<SpanRecord> drills = new ArrayList<>();
    for (Item item : board.getItems()) {
      SpanRecord record = toSpanRecord(item);
      if (record == null) {
        continue;
      }
      allRecords.add(record);
      if (record.kind() == ItemKind.VIA || record.kind() == ItemKind.PIN) {
        drills.add(record);
      }
      if (item instanceof ConductionArea area) {
        int layer = clampLayer(area.getLayer(), layerCount);
        this.poursByLayer[layer].add(area);
      }
    }

    allRecords.sort(DETERMINISTIC_RECORD_ORDER);
    drills.sort(DETERMINISTIC_RECORD_ORDER);
    for (int l = 0; l < layerCount; l++) {
      this.poursByLayer[l].sort(Comparator.comparingInt(Item::getId));
    }
    this.spanRecords = allRecords.toArray(new SpanRecord[0]);
    this.drillRecords = drills.toArray(new SpanRecord[0]);
  }

  private static BoardCoordSpace buildCoordSpace(BasicBoard board) {
    double unitsPerMm =
        board.communication != null ? board.communication.getResolution(Unit.MM) : 1.0;
    IntBox bounds = board.getBoundingBox();
    if (bounds == null || bounds.isEmpty()) {
      BoardOutline outline = board.getOutline();
      bounds = outline != null ? outline.boundingBox() : null;
    }
    if (bounds == null || bounds.isEmpty()) {
      return new BoardCoordSpace(unitsPerMm, 0L, 0L, 0L, 0L);
    }
    return new BoardCoordSpace(unitsPerMm, bounds.ll.x, bounds.ll.y, bounds.ur.x, bounds.ur.y);
  }

  private static LayerStackup buildStackup(BasicBoard board) {
    if (board.layerStructure == null || board.layerStructure.layers == null) {
      return new LayerStackup(List.of());
    }
    Layer[] layers = board.layerStructure.layers;
    List<LayerSpec> specs = new ArrayList<>(layers.length);
    for (int i = 0; i < layers.length; i++) {
      Layer layer = layers[i];
      specs.add(LayerSpec.geometryOnly(i, layer.isSignal, layer.zMm));
    }
    return new LayerStackup(specs);
  }

  /** Returns a lightweight {@link NetGroupingPort} over the board's {@code differentialPairs}. */
  public static NetGroupingPort defaultNetGrouping(BasicBoard board) {
    if (board == null || board.rules == null || board.rules.differentialPairs == null) {
      return NetGroupingPort.NONE;
    }
    return new NetGroupingPort() {
      @Override
      public int groupIdForNet(int netNo) {
        if (netNo <= 0 || board.rules.nets == null) {
          return -1;
        }
        Net net = board.rules.nets.get(netNo);
        if (net == null) {
          return -1;
        }
        DifferentialPair pair = board.rules.differentialPairs.findForNet(net);
        if (pair == null) {
          return -1;
        }
        Net partner = pair.getPartner(net);
        if (partner == null) {
          return -1;
        }
        return Math.min(netNo, partner.netNumber);
      }

      @Override
      public boolean areGrouped(int netA, int netB) {
        if (netA <= 0 || netB <= 0 || netA == netB || board.rules.nets == null) {
          return false;
        }
        Net net = board.rules.nets.get(netA);
        if (net == null) {
          return false;
        }
        DifferentialPair pair = board.rules.differentialPairs.findForNet(net);
        if (pair == null) {
          return false;
        }
        Net partner = pair.getPartner(net);
        return partner != null && partner.netNumber == netB;
      }
    };
  }

  private static int clampLayer(int layer, int layerCount) {
    if (layer < 0) {
      return 0;
    }
    return Math.min(layer, layerCount - 1);
  }

  /** Classifies every concrete Freerouting {@link Item} subtype into {@link ItemKind}. */
  public static ItemKind classify(Item item) {
    return switch (item) {
      case PolylineTrace _ -> ItemKind.TRACE;
      case Via _ -> ItemKind.VIA;
      case Pin _ -> ItemKind.PIN;
      case ConductionArea _ -> ItemKind.CONDUCTION_AREA;
      case ComponentObstacleArea _ -> ItemKind.COMPONENT_KEEPOUT;
      case ViaObstacleArea _ -> ItemKind.VIA_KEEPOUT;
      case WireObstacleArea _ -> ItemKind.WIRE_KEEPOUT;
      case ObstacleArea _ -> ItemKind.KEEPOUT;
      case BoardOutline _ -> ItemKind.BOARD_OUTLINE;
      case ComponentOutline _ -> ItemKind.COMPONENT_OUTLINE;
      default -> null;
    };
  }

  private static SpanRecord toSpanRecord(Item item) {
    ItemKind kind = classify(item);
    if (kind == null) {
      return null;
    }
    IntBox box = item.boundingBox();
    long minX = box != null && !box.isEmpty() ? box.ll.x : 0L;
    long minY = box != null && !box.isEmpty() ? box.ll.y : 0L;
    long maxX = box != null && !box.isEmpty() ? box.ur.x : 0L;
    long maxY = box != null && !box.isEmpty() ? box.ur.y : 0L;
    int primaryNet = item.netCount() > 0 ? item.getNetNumber(0) : 0;
    boolean fixed = item.isShoveFixed() || item.isUserFixed();
    boolean obstacle = !(item instanceof ConductionArea area) || area.getIsObstacle();
    return new SpanRecord(
        item.getId(),
        kind,
        item.firstLayer(),
        item.lastLayer(),
        primaryNet,
        item.clearanceClassIndex(),
        fixed,
        obstacle,
        minX,
        minY,
        maxX,
        maxY);
  }

  @Override
  public BoardCoordSpace coordSpace() {
    return this.coordSpace;
  }

  @Override
  public LayerStackup stackup() {
    return this.stackup;
  }

  @Override
  public NetGroupingPort netGroups() {
    return this.netGroupingPort;
  }

  @Override
  public int clearanceBetween(int classA, int classB, int layer) {
    if (this.board.rules == null || this.board.rules.clearanceMatrix == null) {
      return 0;
    }
    return this.board.rules.clearanceMatrix.getValue(classA, classB, layer, false);
  }

  @Override
  public void querySameLayer(
      long minX,
      long minY,
      long maxX,
      long maxY,
      int layer,
      int ignoreNetNo,
      List<SpanRecord> out) {
    if (this.tree == null || out == null) {
      return;
    }
    IntBox queryBox =
        new IntBox(
            BoardCoordSpace.clampToInt(minX),
            BoardCoordSpace.clampToInt(minY),
            BoardCoordSpace.clampToInt(maxX),
            BoardCoordSpace.clampToInt(maxY));
    this.scratchEntries.clear();
    if (ignoreNetNo > 0) {
      this.scratchIgnoreNet[0] = ignoreNetNo;
      this.tree.overlappingTreeEntries(queryBox, layer, this.scratchIgnoreNet, this.scratchEntries);
    } else {
      this.tree.overlappingTreeEntries(queryBox, layer, EMPTY_INT_ARRAY, this.scratchEntries);
    }
    for (int i = 0, n = this.scratchEntries.size(); i < n; i++) {
      Object obj = this.scratchEntries.get(i).object;
      if (!(obj instanceof Item item)) {
        continue;
      }
      if (ignoreNetNo > 0 && item.netCount() == 1 && item.containsNet(ignoreNetNo)) {
        continue;
      }
      SpanRecord record = toSpanRecord(item);
      if (record != null) {
        out.add(record);
      }
    }
  }

  @Override
  public void queryVerticalWindow(
      long minX,
      long minY,
      long maxX,
      long maxY,
      int minLayer,
      int maxLayer,
      List<SpanRecord> out) {
    if (out == null) {
      return;
    }
    for (int i = 0, n = this.spanRecords.length; i < n; i++) {
      SpanRecord record = this.spanRecords[i];
      if (record.firstLayer() > maxLayer) {
        break;
      }
      if (record.overlapsSpan(minLayer, maxLayer) && record.overlapsBox(minX, minY, maxX, maxY)) {
        out.add(record);
      }
    }
  }

  @Override
  public void querySpanOverlaps(
      long minX,
      long minY,
      long maxX,
      long maxY,
      int minLayer,
      int maxLayer,
      List<SpanRecord> out) {
    if (out == null) {
      return;
    }
    for (int i = 0, n = this.drillRecords.length; i < n; i++) {
      SpanRecord record = this.drillRecords[i];
      if (record.firstLayer() > maxLayer) {
        break;
      }
      if (record.overlapsSpan(minLayer, maxLayer) && record.overlapsBox(minX, minY, maxX, maxY)) {
        out.add(record);
      }
    }
  }

  @Override
  public PourContainment probePour(
      double boardX, double boardY, int targetLayer, double edgeMarginUnits) {
    if (targetLayer < 0 || targetLayer >= this.poursByLayer.length) {
      return PourContainment.OUTSIDE;
    }
    List<ConductionArea> pours = this.poursByLayer[targetLayer];
    if (pours.isEmpty()) {
      return PourContainment.OUTSIDE;
    }
    FloatPoint pt = new FloatPoint(boardX, boardY);
    double margin = Math.max(0.0, edgeMarginUnits);
    boolean insideHole = false;

    for (int i = 0, n = pours.size(); i < n; i++) {
      ConductionArea pour = pours.get(i);
      IntBox box = pour.boundingBox();
      if (box == null
          || box.isEmpty()
          || boardX < (double) box.ll.x - margin
          || boardX > (double) box.ur.x + margin
          || boardY < (double) box.ll.y - margin
          || boardY > (double) box.ur.y + margin) {
        continue;
      }
      Area area = pour.getArea();
      if (area == null || area.isEmpty()) {
        continue;
      }
      if (area.contains(pt)) {
        if (margin > 0.0 && isNearBoundary(area, boardX, boardY, margin)) {
          return PourContainment.NEAR_EDGE;
        }
        return PourContainment.INSIDE_COPPER;
      }
      Shape border = area.getBorder();
      if (border != null && border.contains(pt)) {
        Shape[] holes = area.getHoles();
        if (holes != null) {
          for (Shape hole : holes) {
            if (hole != null && hole.contains(pt)) {
              insideHole = true;
              break;
            }
          }
        }
      }
    }
    return insideHole ? PourContainment.INSIDE_HOLE : PourContainment.OUTSIDE;
  }

  private static boolean isNearBoundary(Area area, double x, double y, double margin) {
    return !area.contains(new FloatPoint(x + margin, y))
        || !area.contains(new FloatPoint(x - margin, y))
        || !area.contains(new FloatPoint(x, y + margin))
        || !area.contains(new FloatPoint(x, y - margin));
  }
}
