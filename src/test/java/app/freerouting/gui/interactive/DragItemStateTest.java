package app.freerouting.gui.interactive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Component;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.gui.rendering.GraphicsContext;
import app.freerouting.gui.workspace.GuiBoardManager;
import app.freerouting.gui.workspace.WorkspaceSettings;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.awt.Dimension;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class DragItemStateTest {

  @Test
  void selectItemToMoveSkipsUnmovableItemsAndPrefersComponentPin() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    WorkspaceSettings settings = mock(WorkspaceSettings.class);
    when(manager.getWorkspaceSettings()).thenReturn(settings);
    when(settings.getDragComponentsEnabled()).thenReturn(true);

    Trace trace = mock(Trace.class);
    ConductionArea conduction = mock(ConductionArea.class);
    BoardOutline outline = mock(BoardOutline.class);
    Via standaloneVia = mock(Via.class);
    when(standaloneVia.getComponentId()).thenReturn(0);
    Pin componentPin = mock(Pin.class);
    when(componentPin.getComponentId()).thenReturn(1);

    var candidate =
        DragState.selectItemToMove(
            List.of(trace, conduction, outline, standaloneVia, componentPin), manager);
    assertTrue(candidate.itemFound());
    assertSame(componentPin, candidate.item());
  }

  @Test
  void selectItemToMovePrefersUnfixedPinOverFixedDrillItem() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    WorkspaceSettings settings = mock(WorkspaceSettings.class);
    when(manager.getWorkspaceSettings()).thenReturn(settings);
    when(settings.getDragComponentsEnabled()).thenReturn(true);

    Via fixedVia = mock(Via.class);
    when(fixedVia.isUserFixed()).thenReturn(true);
    when(fixedVia.getComponentId()).thenReturn(0);

    Pin unfixedPin = mock(Pin.class);
    when(unfixedPin.isUserFixed()).thenReturn(false);
    when(unfixedPin.getComponentId()).thenReturn(2);

    var candidate = DragState.selectItemToMove(List.of(fixedVia, unfixedPin), manager);
    assertTrue(candidate.itemFound());
    assertSame(unfixedPin, candidate.item());
  }

  @Test
  void selectItemToMoveKeepsFixedComponentPinOverLaterFixedVia() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    WorkspaceSettings settings = mock(WorkspaceSettings.class);
    when(manager.getWorkspaceSettings()).thenReturn(settings);
    when(settings.getDragComponentsEnabled()).thenReturn(true);

    Pin fixedPin = mock(Pin.class);
    when(fixedPin.isUserFixed()).thenReturn(true);
    when(fixedPin.getComponentId()).thenReturn(2);

    Via fixedVia = mock(Via.class);
    when(fixedVia.isUserFixed()).thenReturn(true);
    when(fixedVia.getComponentId()).thenReturn(0);

    var candidate = DragState.selectItemToMove(List.of(fixedPin, fixedVia), manager);
    assertTrue(candidate.itemFound());
    assertSame(fixedPin, candidate.item());
  }

  @Test
  void selectItemToMoveRespectsDragComponentsDisabled() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    WorkspaceSettings settings = mock(WorkspaceSettings.class);
    when(manager.getWorkspaceSettings()).thenReturn(settings);
    when(settings.getDragComponentsEnabled()).thenReturn(false);

    Pin componentPin = mock(Pin.class);
    when(componentPin.getComponentId()).thenReturn(1);

    var candidate = DragState.selectItemToMove(List.of(componentPin), manager);
    assertTrue(candidate.itemFound());
    assertNull(candidate.item());
  }

  @Test
  void isItemOrComponentFixedDetectsComponentPositionFixed() throws Exception {
    try (var input =
        Files.newInputStream(TestFixtures.resolvePath("scoring-perfect-two-pin.dsn"))) {
      var board =
          (RoutingBoard) ((BoardReadResult.Success) DsnReader.readBoard(input, null, null)).board();
      Component fixedComponent =
          board.components.add("FIXED_U1", new IntPoint(100, 100), 0.0, true, null, null, true, "");
      GuiBoardManager manager = mock(GuiBoardManager.class);
      when(manager.getRoutingBoard()).thenReturn(board);

      Pin pin = mock(Pin.class);
      when(pin.isUserFixed()).thenReturn(false);
      when(pin.getComponentId()).thenReturn(fixedComponent.id);

      assertTrue(DragState.isItemOrComponentFixed(pin, manager));
    }
  }

  @Test
  void moveToStepsAcrossLargeJumpToTrackCursor() throws Exception {
    try (var input =
        Files.newInputStream(TestFixtures.resolvePath("scoring-perfect-two-pin.dsn"))) {
      var board =
          (RoutingBoard) ((BoardReadResult.Success) DsnReader.readBoard(input, null, null)).board();
      Pin pin =
          board.getPins().stream()
              .filter(p -> p.componentName().equals("U1"))
              .findFirst()
              .orElseThrow();
      Component component = board.components.get(pin.getComponentId());
      assertNotNull(component);
      Point initialLocation = component.getLocation();

      // Add a connecting trace so MoveComponent must use DrillItemMover and step by sampleWidth
      // when the cursor jumps further than pin.minWidth().
      IntPoint pinCenter = pin.getCenter().toFloat().round();
      board.insertTrace(
          new Point[] {pinCenter, new IntPoint(pinCenter.x, pinCenter.y - 5000)},
          0,
          1250,
          new int[] {pin.getNetNumber(0)},
          0,
          app.freerouting.board.model.structure.FixedState.UNFIXED);

      GuiBoardManager manager = mock(GuiBoardManager.class);
      WorkspaceSettings settings = mock(WorkspaceSettings.class);
      when(manager.getLocale()).thenReturn(Locale.ENGLISH);
      when(manager.getRoutingBoard()).thenReturn(board);
      when(manager.getWorkspaceSettings()).thenReturn(settings);
      when(settings.getTracePullTightRegionWidth()).thenReturn(1000);
      when(settings.getTracePullTightAccuracy()).thenReturn(500);
      manager.graphicsContext =
          new GraphicsContext(
              board.getBoundingBox(),
              new Dimension(1200, 900),
              board.layerStructure,
              Locale.ENGLISH);

      FloatPoint start = pin.getCenter().toFloat();
      DragItemState state = new DragItemState(pin, start, null, manager);

      // Jump horizontally by 20000 (> pin.minWidth() = 8000) in a single moveTo call.
      FloatPoint delta = new FloatPoint(20000, 0);
      FloatPoint target = new FloatPoint(start.x + delta.x, start.y + delta.y);
      state.moveTo(target);

      Point movedLocation = component.getLocation();
      assertEquals(
          initialLocation.translateBy(delta.round().differenceBy(Point.ZERO)), movedLocation);
      assertEquals(target.round(), state.previousLocation.round());
    }
  }

  @Test
  void moveToSnapsComponentToConfiguredGrid() throws Exception {
    try (var input =
        Files.newInputStream(TestFixtures.resolvePath("scoring-perfect-two-pin.dsn"))) {
      var board =
          (RoutingBoard) ((BoardReadResult.Success) DsnReader.readBoard(input, null, null)).board();
      Pin pin =
          board.getPins().stream()
              .filter(p -> p.componentName().equals("U1"))
              .findFirst()
              .orElseThrow();
      Component component = board.components.get(pin.getComponentId());
      assertNotNull(component);

      int grid = 5000;
      GuiBoardManager manager = mock(GuiBoardManager.class);
      WorkspaceSettings settings = mock(WorkspaceSettings.class);
      when(manager.getLocale()).thenReturn(Locale.ENGLISH);
      when(manager.getRoutingBoard()).thenReturn(board);
      when(manager.getWorkspaceSettings()).thenReturn(settings);
      when(settings.getHorizontalComponentGrid()).thenReturn(grid);
      when(settings.getVerticalComponentGrid()).thenReturn(grid);
      when(settings.getTracePullTightRegionWidth()).thenReturn(1000);
      when(settings.getTracePullTightAccuracy()).thenReturn(500);
      manager.graphicsContext =
          new GraphicsContext(
              board.getBoundingBox(),
              new Dimension(1200, 900),
              board.layerStructure,
              Locale.ENGLISH);

      FloatPoint start = pin.getCenter().toFloat();
      DragItemState state = new DragItemState(pin, start, null, manager);

      FloatPoint target = new FloatPoint(start.x + 6200, start.y - 3800);
      state.moveTo(target);

      IntPoint snappedLocation = component.getLocation().toFloat().round();
      assertEquals(0, snappedLocation.x % grid);
      assertEquals(0, snappedLocation.y % grid);
    }
  }

  @Test
  void moveToWithGridSnapPreservesNinetyDegreeAngleRestriction() throws Exception {
    try (var input =
        Files.newInputStream(TestFixtures.resolvePath("scoring-perfect-two-pin.dsn"))) {
      var board =
          (RoutingBoard) ((BoardReadResult.Success) DsnReader.readBoard(input, null, null)).board();
      Pin pin =
          board.getPins().stream()
              .filter(p -> p.componentName().equals("U1"))
              .findFirst()
              .orElseThrow();
      Component component = board.components.get(pin.getComponentId());
      assertNotNull(component);

      // Offset component slightly in Y so it is off the vertical grid.
      board.components.move(component.id, new IntPoint(0, 100).differenceBy(Point.ZERO));
      pin.translateBy(new IntPoint(0, 100).differenceBy(Point.ZERO));
      board.rules.setTraceAngleRestriction(AngleRestriction.NINETY_DEGREE);

      Point initialLocation = component.getLocation();
      int grid = 5000;
      GuiBoardManager manager = mock(GuiBoardManager.class);
      WorkspaceSettings settings = mock(WorkspaceSettings.class);
      when(manager.getLocale()).thenReturn(Locale.ENGLISH);
      when(manager.getRoutingBoard()).thenReturn(board);
      when(manager.getWorkspaceSettings()).thenReturn(settings);
      when(settings.getHorizontalComponentGrid()).thenReturn(grid);
      when(settings.getVerticalComponentGrid()).thenReturn(grid);
      when(settings.getTracePullTightRegionWidth()).thenReturn(1000);
      when(settings.getTracePullTightAccuracy()).thenReturn(500);
      manager.graphicsContext =
          new GraphicsContext(
              board.getBoundingBox(),
              new Dimension(1200, 900),
              board.layerStructure,
              Locale.ENGLISH);

      FloatPoint start = pin.getCenter().toFloat();
      DragItemState state = new DragItemState(pin, start, null, manager);

      FloatPoint target = new FloatPoint(start.x + 6200, start.y);
      state.moveTo(target);

      IntPoint movedLocation = component.getLocation().toFloat().round();
      IntPoint initialInt = initialLocation.toFloat().round();
      assertEquals(0, movedLocation.x % grid);
      assertEquals(initialInt.y, movedLocation.y);
    }
  }
}
