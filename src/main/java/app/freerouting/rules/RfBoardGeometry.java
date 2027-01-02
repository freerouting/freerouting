package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.Shape;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds measured RF geometry from a Freerouting board. Coordinates are millimetres. */
public final class RfBoardGeometry {

  // Stackup the RF scoring network was trained on. Its inputs are defined against these values.
  private static final double SIM_HEIGHT_MM = 0.635;
  private static final double SIM_EPSILON = 3.66;
  private static final double SIM_COPPER_MM = 0.035;

  private RfBoardGeometry() {}

  /** Reads pads, copper and the board stackup. A missing stackup uses the v23 measurer fallback. */
  public static RfMeasuredGeometry.Board fromBoard(RoutingBoard board) {
    return fromBoard(board, false);
  }

  /**
   * Same geometry as {@link #fromBoard(RoutingBoard)}, with coordinates rounded to the SES
   * resolution so a live score matches the score of the written session file.
   */
  public static RfMeasuredGeometry.Board fromBoardForScoring(RoutingBoard board) {
    return fromBoard(board, true);
  }

  private static RfMeasuredGeometry.Board fromBoard(RoutingBoard board, boolean snapToSes) {
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    Map<String, List<RfMeasuredGeometry.Pad>> byRef = new LinkedHashMap<>();
    for (Pin pin : board.getPins()) {
      Component component = board.components.get(pin.getComponentId());
      if (component == null) {
        continue;
      }
      FloatPoint center = pin.getCenter().toFloat();
      double[] size = padSize(pin, board);
      String net = netName(board, pin.netCount() == 0 ? 0 : pin.getNetNumber(0));
      RfMeasuredGeometry.Pad pad =
          new RfMeasuredGeometry.Pad(
              component.name,
              pin.name(),
              net,
              mm(center.x, board, snapToSes),
              mm(center.y, board, snapToSes),
              size[0],
              size[1]);
      pads.add(pad);
      byRef.computeIfAbsent(component.name, key -> new ArrayList<>()).add(pad);
    }
    List<RfMeasuredGeometry.Footprint> footprints = new ArrayList<>();
    for (Map.Entry<String, List<RfMeasuredGeometry.Pad>> entry : byRef.entrySet()) {
      footprints.add(new RfMeasuredGeometry.Footprint(entry.getKey(), entry.getValue()));
    }
    List<RfMeasuredGeometry.Track> tracks = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      if (!(trace instanceof PolylineTrace polylineTrace)) {
        continue;
      }
      Polyline lines = polylineTrace.polyline();
      String layer = board.layerStructure.layers[trace.getLayer()].name;
      String net = netName(board, trace.netCount() == 0 ? 0 : trace.getNetNumber(0));
      double width = 2.0 * mm(trace.getHalfWidth(), board);
      for (int i = 0; i < lines.cornerCount() - 1; i++) {
        FloatPoint start = lines.corner(i).toFloat();
        FloatPoint end = lines.corner(i + 1).toFloat();
        tracks.add(
            new RfMeasuredGeometry.Track(
                mm(start.x, board, snapToSes),
                mm(start.y, board, snapToSes),
                null,
                null,
                mm(end.x, board, snapToSes),
                mm(end.y, board, snapToSes),
                width,
                layer,
                net));
      }
    }
    List<RfMeasuredGeometry.Via> vias = new ArrayList<>();
    for (Via via : board.getVias()) {
      FloatPoint center = via.getCenter().toFloat();
      double size = viaSize(via, board);
      vias.add(
          new RfMeasuredGeometry.Via(
              mm(center.x, board, snapToSes),
              mm(center.y, board, snapToSes),
              size,
              netName(board, via.netCount() == 0 ? 0 : via.getNetNumber(0))));
    }
    List<RfMeasuredGeometry.Zone> zones = new ArrayList<>();
    for (ConductionArea area : board.getConductionAreas()) {
      FloatPoint[] corners = area.getArea().cornerApproxArr();
      List<double[]> outline = new ArrayList<>();
      for (FloatPoint corner : corners) {
        outline.add(new double[] {mm(corner.x, board, snapToSes), mm(corner.y, board, snapToSes)});
      }
      zones.add(
          new RfMeasuredGeometry.Zone(
              netName(board, area.netCount() == 0 ? 0 : area.getNetNumber(0)), outline, false));
    }
    return new RfMeasuredGeometry.Board(pads, footprints, tracks, vias, zones, stackup(board));
  }

  private static RfMeasuredGeometry.Stackup stackup(RoutingBoard board) {
    BoardPhysicalStackup physical = board.rules.getPhysicalStackup();
    if (physical != null && physical.isPresent()) {
      BoardPhysicalStackup.LayerProfile profile = physical.preferredMicrostripProfile();
      if (profile.profile() != null) {
        StackupProfile values = profile.profile();
        return new RfMeasuredGeometry.Stackup(
            "board",
            values.dielectricHeightUm() / 1000.0,
            values.er(),
            values.copperThicknessUm() / 1000.0);
      }
    }
    // Matches the v23 measurer when the board file has no usable stackup.
    return new RfMeasuredGeometry.Stackup("simulation", SIM_HEIGHT_MM, SIM_EPSILON, SIM_COPPER_MM);
  }

  private static double[] padSize(Pin pin, RoutingBoard board) {
    Shape shape = pin.getShape(0);
    if (shape == null) {
      return new double[] {0.0, 0.0};
    }
    IntBox box = shape.boundingBox();
    return new double[] {mm(box.width(), board), mm(box.ur.y - box.ll.y, board)};
  }

  private static double viaSize(Via via, RoutingBoard board) {
    Shape shape = via.getShape(0);
    if (shape == null) {
      return 0.6;
    }
    IntBox box = shape.boundingBox();
    return Math.max(mm(box.width(), board), mm(box.ur.y - box.ll.y, board));
  }

  private static String netName(RoutingBoard board, int netNumber) {
    if (netNumber <= 0 || board.rules.nets.get(netNumber) == null) {
      return "";
    }
    return board.rules.nets.get(netNumber).name;
  }

  private static double mm(double boardUnits, RoutingBoard board) {
    return mm(boardUnits, board, false);
  }

  private static double mm(double boardUnits, RoutingBoard board, boolean snapToSes) {
    double units = boardUnits;
    if (snapToSes && board.communication != null) {
      double quantum = board.communication.sesCoordinateQuantumBoard();
      if (Double.isFinite(quantum) && quantum > 0.0) {
        units = Math.rint(boardUnits / quantum) * quantum;
      }
    }
    return PhysicalLengthUnits.boardToMm(units, board.communication);
  }
}
