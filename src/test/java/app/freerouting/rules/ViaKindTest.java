package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

  @Test
  void isAllowedEnforcesLayerCountAndPolicyFlags() {
    // Through-hole is always allowed regardless of partial-span flags or layer count
    assertTrue(ViaKind.THROUGH_HOLE.isAllowed(false, false, 1));
    assertTrue(ViaKind.THROUGH_HOLE.isAllowed(false, false, 2));
    assertTrue(ViaKind.THROUGH_HOLE.isAllowed(false, false, 4));

    // Blind requires blindViasAllowed && layerCount >= 3
    assertFalse(ViaKind.BLIND.isAllowed(true, true, 1));
    assertFalse(ViaKind.BLIND.isAllowed(true, true, 2));
    assertTrue(ViaKind.BLIND.isAllowed(true, false, 3));
    assertFalse(ViaKind.BLIND.isAllowed(false, true, 3));
    assertTrue(ViaKind.BLIND.isAllowed(true, false, 6));

    // Buried requires buriedViasAllowed && layerCount >= 4
    assertFalse(ViaKind.BURIED.isAllowed(true, true, 2));
    assertFalse(ViaKind.BURIED.isAllowed(true, true, 3));
    assertTrue(ViaKind.BURIED.isAllowed(false, true, 4));
    assertFalse(ViaKind.BURIED.isAllowed(true, false, 4));

    // Microvia requires microviasAllowed && layerCount >= 3
    ViaPolicy noMicrovia = new ViaPolicy(true, true, false, false, 4);
    ViaPolicy twoLayer = new ViaPolicy(true, true, true, false, 2);
    ViaPolicy threeLayer = new ViaPolicy(false, false, true, false, 3);
    assertFalse(ViaKind.MICROVIA.isAllowed(noMicrovia));
    assertFalse(ViaKind.MICROVIA.isAllowed(twoLayer));
    assertTrue(ViaKind.MICROVIA.isAllowed(threeLayer));
  }

  @Test
  void classifyMicroviaRequiresExplicitFlagAndAdjacentSpan() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", true),
      new Layer("In2.Cu", true),
      new Layer("B.Cu", true)
    };
    Padstacks padstacks = new Padstacks(new LayerStructure(layers));
    ConvexShape pad = new Circle(new IntPoint(0, 0), 100);

    Padstack adjacentTop =
        padstacks.add("uvia_top", new ConvexShape[] {pad, pad, null, null}, true, false);
    adjacentTop.setMicrovia(true);
    Padstack adjacentInner =
        padstacks.add("uvia_inner", new ConvexShape[] {null, pad, pad, null}, true, false);
    adjacentInner.setMicrovia(true);
    Padstack multiSpan =
        padstacks.add("skip_via", new ConvexShape[] {pad, pad, pad, null}, true, false);
    multiSpan.setMicrovia(true);

    assertEquals(ViaKind.MICROVIA, ViaKind.classify(adjacentTop));
    assertEquals(ViaKind.MICROVIA, ViaKind.classify(adjacentInner));
    assertEquals(ViaKind.BLIND, ViaKind.classify(multiSpan));
  }
}
