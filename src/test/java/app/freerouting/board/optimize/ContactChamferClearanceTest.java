package app.freerouting.board.optimize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.GlobalSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A wide trace ends at 45 degrees on a narrow trace of its net (a necked-down connection, as in
 * discussion #508). Smoothing the acute angle moves the wide end along the narrow trace by (sqrt(2)
 * - 1) * half_width. The wide end then covers copper the narrow trace does not, so the chamfer must
 * keep the clearance to a foreign trace next to it.
 */
class ContactChamferClearanceTest {

  private static final int WIDE_HALF_WIDTH = 2000;
  private static final int NARROW_HALF_WIDTH = 100;

  private RoutingBoard board;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    LayerStructure layers = new LayerStructure(new Layer[] {new Layer("Top", true)});
    BoardRules rules = new BoardRules(layers, ClearanceMatrix.getDefaultInstance(layers, 10));
    rules.createDefaultNetClass();
    board =
        new RoutingBoard(
            new IntBox(0, 0, 100000, 100000),
            layers,
            new PolylineShape[0],
            0,
            rules,
            new Communication());
    board.rules.nets.add("Net1", 1, false);
    board.rules.nets.add("Net2", 2, false);
  }

  /**
   * The foreign trace at x = 27950 clears the wide trace before smoothing. The full chamfer would
   * bring the wide end 50 units into it.
   */
  @ParameterizedTest
  @CsvSource({"FORTYFIVE_DEGREE, true", "FORTYFIVE_DEGREE, false", "NONE, true", "NONE, false"})
  void chamferAlongANarrowContactKeepsTheClearance(
      AngleRestriction restriction, boolean chamferAtStart) {
    PolylineTrace wide = wideTraceOnNarrowContact(restriction, chamferAtStart, 27950, 28500);
    assertEquals(0, violations(), "the board must be clean before smoothing");

    wide.smoothenEndCornersFork(true, 100, null);

    assertEquals(0, violations(), "smoothing must not create a clearance violation");
    assertEquals(1, board.getConnectedSets(1).size());
  }

  /** With room next to the narrow contact, the acute angle is still smoothened. */
  @ParameterizedTest
  @CsvSource({"FORTYFIVE_DEGREE, true", "FORTYFIVE_DEGREE, false", "NONE, true", "NONE, false"})
  void chamferAlongANarrowContactWithRoomIsKept(
      AngleRestriction restriction, boolean chamferAtStart) {
    PolylineTrace wide = wideTraceOnNarrowContact(restriction, chamferAtStart, 20000, 21000);

    assertTrue(wide.smoothenEndCornersFork(true, 100, null));

    assertEquals(0, violations());
    assertEquals(1, board.getConnectedSets(1).size());
  }

  /**
   * Inserts a narrow trace from the junction (30000, 30000) downwards, a wide trace from the
   * junction to the lower right at 45 degrees, and a vertical foreign trace at obstacleX from y =
   * 20000 to obstacleTopY.
   */
  private PolylineTrace wideTraceOnNarrowContact(
      AngleRestriction restriction, boolean chamferAtStart, int obstacleX, int obstacleTopY) {
    board.rules.setTraceAngleRestriction(restriction);
    insertTrace(
        1,
        NARROW_HALF_WIDTH,
        FixedState.UNFIXED,
        new IntPoint(30000, 30000),
        new IntPoint(30000, 15000),
        new IntPoint(25000, 10000));
    Point junction = new IntPoint(30000, 30000);
    Point far = new IntPoint(40000, 20000);
    PolylineTrace wide =
        chamferAtStart
            ? insertTrace(1, WIDE_HALF_WIDTH, FixedState.UNFIXED, junction, far)
            : insertTrace(1, WIDE_HALF_WIDTH, FixedState.UNFIXED, far, junction);
    insertTrace(
        2,
        NARROW_HALF_WIDTH,
        FixedState.USER_FIXED,
        new IntPoint(obstacleX, 20000),
        new IntPoint(obstacleX, obstacleTopY));
    return wide;
  }

  private PolylineTrace insertTrace(
      int net, int halfWidth, FixedState fixedState, Point... points) {
    return board.insertTraceWithoutCleaning(
        new Polyline(points), 0, halfWidth, new int[] {net}, 1, fixedState);
  }

  private int violations() {
    return new DesignRulesChecker(board, null).getAllClearanceViolations().size();
  }
}
