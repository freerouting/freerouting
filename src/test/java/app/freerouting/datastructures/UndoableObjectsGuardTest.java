package app.freerouting.datastructures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Vector;
import org.junit.jupiter.api.Test;

class UndoableObjectsGuardTest {

  private static final class DummyStorable implements UndoableObjects.Storable {
    private final String name;

    DummyStorable(String name) {
      this.name = name;
    }

    @Override
    public int compareTo(Object other) {
      return this.name.compareTo(((DummyStorable) other).name);
    }

    @Override
    public Object clone() {
      return new DummyStorable(this.name);
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void undoAbortsWithoutMutatingStateWhenDeletedStackIsOutOfSync() throws Exception {
    UndoableObjects store = new UndoableObjects();
    store.generateSnapshot();
    DummyStorable item = new DummyStorable("a");
    store.insert(item);

    // Corrupt deletedObjectsStack to simulate out-of-sync snapshot stack
    Field stackField = UndoableObjects.class.getDeclaredField("deletedObjectsStack");
    stackField.setAccessible(true);
    Vector<Collection<UndoableObjects.UndoableObjectNode>> stack =
        (Vector<Collection<UndoableObjects.UndoableObjectNode>>) stackField.get(store);
    stack.clear();

    Field versionField = UndoableObjects.class.getDeclaredField("version");
    versionField.setAccessible(true);
    long versionBefore = (long) versionField.get(store);

    List<UndoableObjects.Storable> cancelled = new ArrayList<>();
    List<UndoableObjects.Storable> restored = new ArrayList<>();

    assertFalse(store.undo(cancelled, restored));
    assertTrue(cancelled.isEmpty(), "cancelledObjects must remain untouched on aborted undo");
    assertTrue(restored.isEmpty(), "restoredObjects must remain untouched on aborted undo");
    assertEquals(versionBefore, (long) versionField.get(store));
    Field objectsField = UndoableObjects.class.getDeclaredField("objects");
    objectsField.setAccessible(true);
    java.util.Map<?, ?> objects = (java.util.Map<?, ?>) objectsField.get(store);
    assertEquals(1, objects.size(), "Inserted object must remain intact");
  }

  @Test
  @SuppressWarnings("unchecked")
  void redoAbortsWithoutMutatingStateWhenDeleteListEntryIsNull() throws Exception {
    UndoableObjects store = new UndoableObjects();
    store.generateSnapshot();
    DummyStorable item = new DummyStorable("b");
    store.insert(item);
    assertTrue(store.undo(null, null));

    Field stackField = UndoableObjects.class.getDeclaredField("deletedObjectsStack");
    stackField.setAccessible(true);
    Vector<Collection<UndoableObjects.UndoableObjectNode>> stack =
        (Vector<Collection<UndoableObjects.UndoableObjectNode>>) stackField.get(store);
    stack.set(0, null);

    Field versionField = UndoableObjects.class.getDeclaredField("version");
    versionField.setAccessible(true);
    long versionBefore = (long) versionField.get(store);

    List<UndoableObjects.Storable> cancelled = new ArrayList<>();
    List<UndoableObjects.Storable> restored = new ArrayList<>();

    assertFalse(store.redo(cancelled, restored));
    assertTrue(cancelled.isEmpty(), "cancelledObjects must remain untouched on aborted redo");
    assertTrue(restored.isEmpty(), "restoredObjects must remain untouched on aborted redo");
    assertEquals(versionBefore, (long) versionField.get(store));
  }
}
