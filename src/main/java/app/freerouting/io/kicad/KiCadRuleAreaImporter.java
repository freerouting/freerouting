package app.freerouting.io.kicad;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolygonShape;
import app.freerouting.io.kicad.KiCadBoardZones.RuleArea;
import app.freerouting.rules.DefaultItemClearanceClasses;
import java.util.List;

/**
 * Inserts polygonal KiCad {@code (keepout ...)} rule areas read from {@code .kicad_pcb} into a
 * {@link RoutingBoard} as {@code WireObstacleArea}, {@code ViaObstacleArea}, and {@code
 * ComponentObstacleArea} items.
 *
 * <p>Freerouting has no dedicated pad-only or copper-pour-only {@code ObstacleArea} item types, so
 * {@code (pads not_allowed)} and {@code (copperpour not_allowed)} flags are preserved on {@link
 * RuleArea} for rule evaluation while rule areas without track, via, or footprint restrictions are
 * counted as skipped here.
 */
public final class KiCadRuleAreaImporter {

  private KiCadRuleAreaImporter() {}

  /** Summary counts of an import, for logging and tests. */
  public record Result(
      int ruleAreas, int wireAreas, int viaAreas, int componentAreas, int skipped) {}

  /**
   * Inserts all polygonal rule areas from {@code boardZones} onto matching copper layers of {@code
   * board}.
   */
  public static Result insert(RoutingBoard board, KiCadBoardZones boardZones) {
    if (board == null || boardZones == null || boardZones.ruleAreas().isEmpty()) {
      return new Result(0, 0, 0, 0, 0);
    }
    Communication communication = board.communication;
    int clearanceClass =
        board
            .rules
            .getDefaultNetClass()
            .defaultItemClearanceClasses
            .get(DefaultItemClearanceClasses.ItemClass.AREA);
    List<String> kicadLayers = boardZones.copperLayers();
    int ruleAreas = 0;
    int wireAreas = 0;
    int viaAreas = 0;
    int componentAreas = 0;
    int skipped = 0;
    for (RuleArea ruleArea : boardZones.ruleAreas()) {
      if (!ruleArea.tracksNotAllowed()
          && !ruleArea.viasNotAllowed()
          && !ruleArea.footprintsNotAllowed()) {
        skipped++;
        continue;
      }
      PolygonShape shape = toPolygon(ruleArea, communication);
      if (shape == null) {
        skipped++;
        continue;
      }
      boolean inserted = false;
      List<String> resolved = KiCadBoardZones.resolveLayers(ruleArea.layers(), kicadLayers);
      for (String layerName : resolved) {
        int layer = board.layerStructure.getNo(layerName);
        if (layer < 0 && kicadLayers.size() == board.getLayerCount()) {
          layer = kicadLayers.indexOf(layerName);
        }
        if (layer < 0) {
          skipped++;
          continue;
        }
        if (ruleArea.tracksNotAllowed()) {
          board.insertWireObstacle(shape, layer, clearanceClass, FixedState.SYSTEM_FIXED);
          wireAreas++;
          inserted = true;
        }
        if (ruleArea.viasNotAllowed()) {
          board.insertViaObstacle(shape, layer, clearanceClass, FixedState.SYSTEM_FIXED);
          viaAreas++;
          inserted = true;
        }
        if (ruleArea.footprintsNotAllowed()) {
          board.insertComponentObstacle(shape, layer, clearanceClass, FixedState.SYSTEM_FIXED);
          componentAreas++;
          inserted = true;
        }
      }
      if (inserted) {
        ruleAreas++;
      } else if (resolved.isEmpty()) {
        skipped++;
      }
    }
    return new Result(ruleAreas, wireAreas, viaAreas, componentAreas, skipped);
  }

  private static PolygonShape toPolygon(RuleArea ruleArea, Communication communication) {
    int count = ruleArea.cornerCount();
    if (count < 3) {
      return null;
    }
    Point[] points = new Point[count];
    for (int i = 0; i < count; i++) {
      // KiCad y axis points down, DSN y axis points up
      FloatPoint boardPt =
          communication.coordinateTransform.dsnToBoard(
              new double[] {
                Unit.scale(ruleArea.xUm()[i], Unit.UM, communication.unit),
                Unit.scale(-ruleArea.yUm()[i], Unit.UM, communication.unit)
              });
      points[i] = boardPt.round();
    }
    PolygonShape shape = new PolygonShape(points);
    if (shape.borderLineCount() < 3 || shape.isEmpty()) {
      return null;
    }
    if (shape.splitToConvex() == null) {
      PolygonShape hull = shape.convexHull();
      return hull.borderLineCount() >= 3 && hull.splitToConvex() != null ? hull : null;
    }
    return shape;
  }
}
