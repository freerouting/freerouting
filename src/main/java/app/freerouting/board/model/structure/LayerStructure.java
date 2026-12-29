package app.freerouting.board.model.structure;

import java.io.Serializable;

/** Describes the layer structure of the board. */
public class LayerStructure implements Serializable {

  private static final long serialVersionUID = -4019968265602504335L;

  public final Layer[] layers;

  /** Creates a new instance of LayerStructure. */
  public LayerStructure(Layer[] layers) {
    this.layers = layers;
  }

  /**
   * Returns the index of the layer with the name name in the array layers, -1, if layers contains
   * no layer with name name.
   */
  public int getNo(String name) {
    for (int i = 0; i < layers.length; i++) {
      if (name.equals(layers[i].name)) {
        return i;
      }
    }
    return -1;
  }

  /** Returns the index of layer in the array layers, or -1, if layers does not contain layer. */
  public int getNo(Layer layer) {
    for (int i = 0; i < layers.length; i++) {
      if (layer == layers[i]) {
        return i;
      }
    }
    return -1;
  }

  /** Returns the count of signal layers of this layerStructure. */
  public int signalLayerCount() {
    int foundSignalLayers = 0;
    for (int i = 0; i < layers.length; i++) {
      if (layers[i].isSignal) {
        ++foundSignalLayers;
      }
    }
    return foundSignalLayers;
  }

  /** Gets the no-th signal layer of this layer structure. */
  public Layer getSignalLayer(int no) {
    int foundSignalLayers = 0;
    for (int i = 0; i < layers.length; i++) {
      if (layers[i].isSignal) {
        if (no == foundSignalLayers) {
          return layers[i];
        }
        ++foundSignalLayers;
      }
    }
    return layers[layers.length - 1];
  }

  /** Returns the count of signal layers with a smaller number than layer. */
  public int getSignalLayerNo(Layer layer) {
    int foundSignalLayers = 0;
    for (int i = 0; i < layers.length; i++) {
      if (layers[i] == layer) {
        return foundSignalLayers;
      }
      if (layers[i].isSignal) {
        ++foundSignalLayers;
      }
    }
    return -1;
  }

  /** Gets the layer number of the signalLayerNo-th signal layer in this layer structure. */
  public int getLayerNo(int signalLayerNo) {
    Layer currentSignalLayer = getSignalLayer(signalLayerNo);
    return getNo(currentSignalLayer);
  }

  /**
   * Returns the optional Z position in millimeters of {@code layerNo}, or {@code null} if the index
   * is out of bounds or the layer's Z position is unknown.
   */
  public Double getLayerZMm(int layerNo) {
    if (layerNo < 0 || layerNo >= layers.length) {
      return null;
    }
    return layers[layerNo].zMm;
  }

  /**
   * Returns the vertical via length in millimeters between {@code firstLayer} and {@code
   * lastLayer}. Returns {@code 0.0} when either layer index is out of bounds, the indices are
   * equal, or either layer has an unknown Z position.
   */
  public double viaLengthMm(int firstLayer, int lastLayer) {
    if (firstLayer < 0
        || firstLayer >= layers.length
        || lastLayer < 0
        || lastLayer >= layers.length
        || firstLayer == lastLayer) {
      return 0.0;
    }
    Double zFirst = layers[firstLayer].zMm;
    Double zLast = layers[lastLayer].zMm;
    if (zFirst == null || zLast == null) {
      return 0.0;
    }
    return Math.abs(zLast - zFirst);
  }

  /**
   * Returns a new {@link LayerStructure} with Z positions filled in from {@code zMmByLayerName} for
   * layers whose name matches (preserving any already-known Z position when absent from the map).
   */
  public LayerStructure withLayerZPositions(java.util.Map<String, Double> zMmByLayerName) {
    if (zMmByLayerName == null || zMmByLayerName.isEmpty()) {
      return this;
    }
    Layer[] updated = new Layer[layers.length];
    boolean changed = false;
    for (int i = 0; i < layers.length; i++) {
      Layer layer = layers[i];
      Double z = zMmByLayerName.get(layer.name);
      if (z != null && Double.isFinite(z) && !z.equals(layer.zMm)) {
        updated[i] = new Layer(layer.name, layer.isSignal, z);
        changed = true;
      } else {
        updated[i] = layer;
      }
    }
    return changed ? new LayerStructure(updated) : this;
  }

  /**
   * Fills missing layer Z positions in place from {@code zMmByLayerName} without overwriting
   * already-known Z positions. Returns the number of layers updated.
   */
  public int applyLayerZPositions(java.util.Map<String, Double> zMmByLayerName) {
    if (zMmByLayerName == null || zMmByLayerName.isEmpty()) {
      return 0;
    }
    int updated = 0;
    for (int i = 0; i < layers.length; i++) {
      Layer layer = layers[i];
      if (layer != null && layer.zMm == null) {
        Double z = zMmByLayerName.get(layer.name);
        if (z != null && Double.isFinite(z)) {
          layers[i] = new Layer(layer.name, layer.isSignal, z);
          updated++;
        }
      }
    }
    return updated;
  }

  /**
   * Error when a signal layer shares its name with another layer. Specctra import places both
   * layers on the first match, so the routed result cannot be imported safely. Returns {@code null}
   * when every signal layer name is unique.
   */
  public String duplicateSignalLayerError() {
    for (int i = 0; i < layers.length; i++) {
      if (layers[i] == null || layers[i].name == null || !layers[i].isSignal) {
        continue;
      }
      for (int j = 0; j < layers.length; j++) {
        if (j != i && layers[j] != null && layers[i].name.equals(layers[j].name)) {
          int first = Math.min(i, j);
          int second = Math.max(i, j);
          return "Layers "
              + first
              + " and "
              + second
              + " are both named '"
              + layers[i].name
              + "'. Rename them in the CAD program. The routed result cannot be imported safely"
              + " while two layers share a name.";
        }
      }
    }
    return null;
  }

  /**
   * Warning when plane layers that are not routed share a name. Returns {@code null} when there is
   * no such duplicate.
   */
  public String duplicatePlaneLayerWarning() {
    if (duplicateSignalLayerError() != null) {
      return null;
    }
    for (int i = 0; i < layers.length; i++) {
      if (layers[i] == null || layers[i].name == null || layers[i].isSignal) {
        continue;
      }
      for (int j = i + 1; j < layers.length; j++) {
        if (layers[j] != null && !layers[j].isSignal && layers[i].name.equals(layers[j].name)) {
          return "Plane layers "
              + i
              + " and "
              + j
              + " are both named '"
              + layers[i].name
              + "'. They are not routed, but the shared name can still confuse import. Rename them"
              + " in the CAD program.";
        }
      }
    }
    return null;
  }
}
