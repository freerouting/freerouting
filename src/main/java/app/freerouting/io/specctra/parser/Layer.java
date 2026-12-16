package app.freerouting.io.specctra.parser;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedList;

/** Describes a layer in a Specctra dsn file. */
public class Layer {

  /** All layers of the board. */
  public static final Layer PCB = new Layer("pcb", -1, false);

  /** The signal layers. */
  public static final Layer SIGNAL = new Layer("signal", -1, true);

  public final String name;
  public final int no;
  public final boolean isSignal;
  public final Collection<String> netNames;
  public final Double zMm;

  /**
   * Creates a new instance of Layer. no is the physical layer number starting with 0 at the
   * component side and ending at the solder side. If isSignal, the layer is a signal layer,
   * otherwise it is a powerground layer. For Layer objects describing more than 1 layer the number
   * is -1. netNames is a list of nets for this layer, if the layer is a power plane.
   */
  public Layer(String name, int no, boolean isSignal, Collection<String> netNames) {
    this(name, no, isSignal, netNames, null);
  }

  /**
   * Creates a new instance of Layer with an optional Z position in millimeters from the top of the
   * board.
   */
  public Layer(String name, int no, boolean isSignal, Collection<String> netNames, Double zMm) {
    this.name = name;
    this.no = no;
    this.isSignal = isSignal;
    this.netNames = netNames;
    this.zMm = zMm;
  }

  /**
   * Creates a new instance of Layer. no is the physical layer number starting with 0 at the
   * component side and ending at the solder side. If isSignal, the layer is a signal layer,
   * otherwise it is a powerground layer. For Layer objects describing more than 1 layer the number
   * is -1.
   */
  public Layer(String name, int no, boolean isSignal) {
    this(name, no, isSignal, new LinkedList<>(), null);
  }

  /** Writes a layer scope in the structure scope. */
  public static void writeScope(
      WriteScopeParameter scopeParameter, int layerIndex, boolean writeRule) throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("layer ");
    app.freerouting.board.model.structure.Layer boardLayer =
        scopeParameter.board.layerStructure.layers[layerIndex];
    scopeParameter.identifierType.write(boardLayer.name, scopeParameter.file);
    scopeParameter.file.newLine();
    scopeParameter.file.write("(type ");
    if (boardLayer.isSignal) {
      scopeParameter.file.write("signal)");
    } else {
      scopeParameter.file.write("power)");
    }
    if (boardLayer.zMm != null) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(property (z_mm ");
      scopeParameter.file.write(Double.toString(boardLayer.zMm));
      scopeParameter.file.write("))");
    }
    if (writeRule) {
      Rule.writeDefaultRule(scopeParameter, layerIndex);
    }
    scopeParameter.file.endScope();
  }
}
