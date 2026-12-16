package app.freerouting.gui.workspace.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.gui.workspace.GuiBoardManager;
import app.freerouting.gui.workspace.progress.ScreenMessages;
import org.junit.jupiter.api.Test;

class GuiBoardLayerControllerTest {

  @Test
  void changeUserUnitUpdatesUnitLabelAndReformatsCurrentMousePosition() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    ScreenMessages screenMessages = mock(ScreenMessages.class);
    when(manager.getScreenMessages()).thenReturn(screenMessages);

    CoordinateTransform initialTransform = new CoordinateTransform(1.0, Unit.MIL, 1.0, Unit.UM);
    when(manager.getCoordinateTransform()).thenReturn(initialTransform);
    when(manager.getCurrentMousePosition()).thenReturn(new FloatPoint(2540.0, 5080.0));

    GuiBoardLayerController controller = new GuiBoardLayerController(manager);
    controller.changeUserUnit(Unit.MM);

    verify(screenMessages).setUnitLabel(Unit.MM.toString());
    FloatPoint expectedMm = manager.coordinateTransform.boardToUser(new FloatPoint(2540.0, 5080.0));
    verify(screenMessages)
        .setMousePosition(
            argThat(
                pt ->
                    Math.abs(pt.x - expectedMm.x) < 1e-6 && Math.abs(pt.y - expectedMm.y) < 1e-6));
  }

  @Test
  void changeUserUnitSkipsMousePositionWhenNoCursorPositionRecorded() {
    GuiBoardManager manager = mock(GuiBoardManager.class);
    ScreenMessages screenMessages = mock(ScreenMessages.class);
    when(manager.getScreenMessages()).thenReturn(screenMessages);

    CoordinateTransform initialTransform = new CoordinateTransform(1.0, Unit.MIL, 1.0, Unit.UM);
    when(manager.getCoordinateTransform()).thenReturn(initialTransform);
    when(manager.getCurrentMousePosition()).thenReturn(null);

    GuiBoardLayerController controller = new GuiBoardLayerController(manager);
    controller.changeUserUnit(Unit.MM);

    verify(screenMessages).setUnitLabel(Unit.MM.toString());
    verify(screenMessages, never()).setMousePosition(any());
  }
}
