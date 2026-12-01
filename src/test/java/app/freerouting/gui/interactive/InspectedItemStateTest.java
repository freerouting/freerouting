package app.freerouting.gui.interactive;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.gui.workspace.GuiBoardManager;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InspectedItemStateTest {

  @Test
  void keyTypedFAndUFixAndUnfixSelectedItemsIncludingInputFixedWithUndoAndRatsnest() {
    GuiBoardManager mockManager = mock(GuiBoardManager.class);
    when(mockManager.getLocale()).thenReturn(Locale.ENGLISH);

    Item unfixedItem = mock(Item.class);
    when(unfixedItem.getFixedState()).thenReturn(FixedState.UNFIXED);

    Trace inputFixedTrace = mock(Trace.class);
    when(inputFixedTrace.getFixedState()).thenReturn(FixedState.INPUT_FIXED);
    when(inputFixedTrace.netCount()).thenReturn(1);
    when(inputFixedTrace.getNetNumber(0)).thenReturn(3);

    Item systemFixedItem = mock(Item.class);
    when(systemFixedItem.getFixedState()).thenReturn(FixedState.SYSTEM_FIXED);

    Set<Item> selected =
        new LinkedHashSet<>(List.of(unfixedItem, inputFixedTrace, systemFixedItem));
    InspectedItemState state = InspectedItemState.getInstance(selected, null, mockManager);

    InteractiveState afterF = state.keyTyped('f');
    assertSame(state, afterF);
    verify(unfixedItem).setFixedState(FixedState.USER_FIXED);
    verify(inputFixedTrace, never()).setFixedState(FixedState.USER_FIXED);
    verify(systemFixedItem, never()).setFixedState(FixedState.USER_FIXED);

    InteractiveState afterU = state.keyTyped('u');
    assertSame(state, afterU);
    verify(inputFixedTrace).unfixByUser();
    verify(systemFixedItem).unfixByUser();
    verify(mockManager, times(2)).generateSnapshot();
    verify(mockManager).updateRatsnest(3);
    verify(mockManager, never()).undo();
    verify(mockManager, times(2)).repaint();
  }

  @Test
  void controllerDispatchesFixAndUnfixWhenInInspectedState() {
    GuiBoardManager mockManager = mock(GuiBoardManager.class);
    when(mockManager.getLocale()).thenReturn(Locale.ENGLISH);
    when(mockManager.isBoardReadOnly()).thenReturn(true);

    Item item = mock(Item.class);
    when(item.getFixedState()).thenReturn(FixedState.SHOVE_FIXED);

    InteractiveStateController controller = new InteractiveStateController(mockManager);
    InspectedItemState state = InspectedItemState.getInstance(Set.of(item), null, mockManager);
    controller.setState(state);

    controller.fixSelectedItems();
    verify(item).setFixedState(FixedState.USER_FIXED);

    controller.unfixSelectedItems();
    verify(item).unfixByUser();
  }
}
