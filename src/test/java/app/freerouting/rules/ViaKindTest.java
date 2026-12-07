package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntPoint;
import org.junit.jupiter.api.Test;

class ViaKindTest {

  @Test
  void classifyByLayerSpanAcrossBoardLayerCounts() {
    // 1-layer and 2-layer boards
    assertEquals(ViaKind.THROUGH_HOLE, ViaKind.classify(0, 0, 1));
    assertEquals(ViaKind.THROUGH_HOLE, ViaKind.classify(0, 1, 2));

    // 4-layer board
    assertEquals(ViaKind.THROUGH_HOLE, ViaKind.classify(0, 3, 4));
    assertEquals(ViaKind.BLIND, ViaKind.classify(0, 1, 4));
    assertEquals(ViaKind.BLIND, ViaKind.classify(0, 2, 4));
    assertEquals(ViaKind.BLIND, ViaKind.classify(1, 3, 4));
    assertEquals(ViaKind.BLIND, ViaKind.classify(2, 3, 4));
    assertEquals(ViaKind.BURIED, ViaKind.classify(1, 2, 4));

    // 6-layer board
    assertEquals(ViaKind.THROUGH_HOLE, ViaKind.classify(0, 5, 6));
    assertEquals(ViaKind.BLIND, ViaKind.classify(0, 2, 6));
    assertEquals(ViaKind.BLIND, ViaKind.classify(3, 5, 6));
    assertEquals(ViaKind.BURIED, ViaKind.classify(1, 2, 6));
    assertEquals(ViaKind.BURIED, ViaKind.classify(2, 4, 6));
    assertEquals(ViaKind.BURIED, ViaKind.classify(1, 4, 6));
  }

  @Test
  void classifyPadstackAndRejectNull() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", true),
      new Layer("In2.Cu", true),
      new Layer("B.Cu", true)
    };
    Padstacks padstacks = new Padstacks(new LayerStructure(layers));
    ConvexShape pad = new Circle(new IntPoint(0, 0), 250);

    Padstack through =
        padstacks.add("via_through", new ConvexShape[] {pad, pad, pad, pad}, true, false);
    Padstack blindTop =
        padstacks.add("via_blind_top", new ConvexShape[] {pad, pad, null, null}, true, false);
    Padstack blindBottom =
        padstacks.add("via_blind_bot", new ConvexShape[] {null, null, pad, pad}, true, false);
    Padstack buried =
        padstacks.add("via_buried", new ConvexShape[] {null, pad, pad, null}, true, false);

    assertEquals(ViaKind.THROUGH_HOLE, ViaKind.classify(through));
    assertEquals(ViaKind.BLIND, ViaKind.classify(blindTop));
    assertEquals(ViaKind.BLIND, ViaKind.classify(blindBottom));
    assertEquals(ViaKind.BURIED, ViaKind.classify(buried));
    assertThrows(NullPointerException.class, () -> ViaKind.classify(null));
  }
}
