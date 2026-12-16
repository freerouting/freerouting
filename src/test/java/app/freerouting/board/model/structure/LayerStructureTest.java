package app.freerouting.board.model.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link Layer} and {@link LayerStructure} Z-position storage and serialization. */
class LayerStructureTest {

  @Test
  void testSerialVersionUidsMatchPinnedBaseline() {
    assertEquals(
        3108538657111497055L,
        ObjectStreamClass.lookup(Layer.class).getSerialVersionUID(),
        "Layer serialVersionUID must match baseline");
    assertEquals(
        -4019968265602504335L,
        ObjectStreamClass.lookup(LayerStructure.class).getSerialVersionUID(),
        "LayerStructure serialVersionUID must match baseline");
  }

  @Test
  void testNonFiniteZRejected() {
    assertThrows(IllegalArgumentException.class, () -> new Layer("F.Cu", true, Double.NaN));
    assertThrows(
        IllegalArgumentException.class, () -> new Layer("F.Cu", true, Double.POSITIVE_INFINITY));
    assertThrows(
        IllegalArgumentException.class, () -> new Layer("F.Cu", true, Double.NEGATIVE_INFINITY));
  }

  @Test
  void testTwoLayerViaLengthMm() {
    LayerStructure structure =
        new LayerStructure(
            new Layer[] {
              new Layer("F.Cu", true, 0.0175), new Layer("B.Cu", true, 1.5825),
            });

    assertEquals(0.0175, structure.getLayerZMm(0), 1e-9);
    assertEquals(1.5825, structure.getLayerZMm(1), 1e-9);
    assertEquals(1.565, structure.viaLengthMm(0, 1), 1e-9);
    assertEquals(1.565, structure.viaLengthMm(1, 0), 1e-9);
    assertEquals(0.0, structure.viaLengthMm(0, 0), 1e-9);
  }

  @Test
  void testFourLayerThroughBlindAndBuriedViaLengths() {
    LayerStructure structure =
        new LayerStructure(
            new Layer[] {
              new Layer("F.Cu", true, 0.0175),
              new Layer("In1.Cu", false, 0.2175),
              new Layer("In2.Cu", false, 1.3825),
              new Layer("B.Cu", true, 1.5825),
            });

    // Through via: F.Cu -> B.Cu
    assertEquals(1.565, structure.viaLengthMm(0, 3), 1e-9);
    // Blind vias: F.Cu -> In1.Cu and In2.Cu -> B.Cu
    assertEquals(0.200, structure.viaLengthMm(0, 1), 1e-9);
    assertEquals(0.200, structure.viaLengthMm(2, 3), 1e-9);
    // Buried via: In1.Cu -> In2.Cu
    assertEquals(1.165, structure.viaLengthMm(1, 2), 1e-9);
  }

  @Test
  void testUnknownZAndOutOfBoundsReturnZero() {
    LayerStructure structure =
        new LayerStructure(
            new Layer[] {
              new Layer("F.Cu", true, 0.0175),
              new Layer("In1.Cu", true),
              new Layer("B.Cu", true, null),
            });

    assertNull(structure.getLayerZMm(1));
    assertNull(structure.getLayerZMm(-1));
    assertNull(structure.getLayerZMm(3));

    assertEquals(0.0, structure.viaLengthMm(0, 1), 1e-9);
    assertEquals(0.0, structure.viaLengthMm(1, 2), 1e-9);
    assertEquals(0.0, structure.viaLengthMm(-1, 0), 1e-9);
    assertEquals(0.0, structure.viaLengthMm(0, 3), 1e-9);
  }

  @Test
  void testSerializationRoundTripPreservesZ() throws Exception {
    LayerStructure original =
        new LayerStructure(
            new Layer[] {
              new Layer("F.Cu", true, 0.0), new Layer("B.Cu", true, 1.6), new Layer("Spare", false),
            });

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (ObjectOutputStream out = new ObjectOutputStream(baos)) {
      out.writeObject(original);
    }

    try (ObjectInputStream in =
        new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
      LayerStructure reloaded = (LayerStructure) in.readObject();
      assertNotNull(reloaded);
      assertEquals(3, reloaded.layers.length);
      assertEquals(0.0, reloaded.layers[0].zMm, 1e-9);
      assertEquals(1.6, reloaded.layers[1].zMm, 1e-9);
      assertNull(reloaded.layers[2].zMm);
      assertEquals(1.6, reloaded.viaLengthMm(0, 1), 1e-9);
      assertEquals(0.0, reloaded.viaLengthMm(0, 2), 1e-9);
    }
  }
}
