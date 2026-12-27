package app.freerouting.core.library;

import app.freerouting.board.actions.ItemInfoPrinter;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.logger.FRLogger;
import app.freerouting.util.TextManager;
import java.io.Serializable;
import java.util.Collection;
import java.util.LinkedList;
import java.util.Locale;
import java.util.Objects;

/** Describes padstack masks for pins or vias located at the origin. */
public class Padstack implements Comparable<Padstack>, ItemInfoPrinter.Printable, Serializable {

  private static final long serialVersionUID = 6835750667897173121L;

  public final String name;
  public final int id;

  /** Whether vias of the own net may overlap with this padstack. */
  public final boolean attachAllowed;

  /**
   * If false, the layers of the padstack are mirrored, if it is placed on the back side. The
   * default is false.
   */
  public final boolean placedAbsolute;

  private final ConvexShape[] shapes;

  /**
   * Auxiliary convex shapes per layer for non-convex custom pads. The primary convex shape in
   * {@link #shapes} serves as the core connection target, while auxiliary shapes represent the
   * remaining copper geometry to be placed as obstacles of the same net.
   */
  private final ConvexShape[][] auxiliaryShapes;

  /** The exact copper of round and oval pads per layer, behind their bounding shapes; or null. */
  private PadOval[] ovals;

  /** True if this padstack contains non-convex custom pad geometry. */
  public boolean hasNonConvexGeometry;

  /** Pointer to the padstack list containing this padstack. */
  private final Padstacks padstackList;

  /**
   * True for padstacks whose copper-layer shapes were synthesized from the drill radius because the
   * source padstack had no copper at all (non-plated holes). Such shapes exist only so the hole
   * becomes an obstacle for routing and DRC; they must not be treated as real copper (e.g. not
   * re-exported).
   */
  public boolean holeOnly;

  /** Native drill radius in board units; zero means no drill. Null retains DSN inference. */
  public Double explicitDrillRadius;

  /** Whether this padstack represents a laser-drilled HDI microvia. */
  private boolean microvia;

  /** Cached drill radius to avoid repeated regex parsing on every render call. */
  private transient Double cachedDrillRadius;

  /** Creates a new Padstack with one shape per board layer. */
  Padstack(
      String name,
      int id,
      ConvexShape[] shapes,
      boolean isDrillable,
      boolean placedAbsolute,
      Padstacks padstackList) {
    this(name, id, shapes, null, isDrillable, placedAbsolute, padstackList);
  }

  /** Creates a new Padstack with one shape per board layer and auxiliary shapes for custom pads. */
  Padstack(
      String name,
      int id,
      ConvexShape[] shapes,
      ConvexShape[][] auxiliaryShapes,
      boolean isDrillable,
      boolean placedAbsolute,
      Padstacks padstackList) {
    this.shapes = shapes;
    this.auxiliaryShapes = auxiliaryShapes;
    this.name = name;
    this.id = id;
    this.attachAllowed = isDrillable;
    this.placedAbsolute = placedAbsolute;
    this.padstackList = padstackList;
  }

  /** Compares 2 padstacks by name. Useful for example to display padstacks in alphabetic order. */
  @Override
  public int compareTo(Padstack other) {
    Objects.requireNonNull(other, "other padstack cannot be null");
    int res = this.name.compareToIgnoreCase(other.name);
    if (res != 0) {
      return res;
    }
    res = this.name.compareTo(other.name);
    if (res != 0) {
      return res;
    }
    return Integer.compare(this.id, other.id);
  }

  public Double getExplicitDrillRadius() {
    return this.explicitDrillRadius;
  }

  public void setExplicitDrillRadius(Double explicitDrillRadius) {
    this.explicitDrillRadius = explicitDrillRadius;
    this.cachedDrillRadius = null;
  }

  /** Returns whether this padstack is marked as a laser-drilled microvia. */
  public boolean isMicrovia() {
    return this.microvia;
  }

  /** Marks whether this padstack is a laser-drilled microvia. */
  public void setMicrovia(boolean microvia) {
    this.microvia = microvia;
  }

  /**
   * Returns the drill radius of this padstack in board units. The result is cached after the first
   * computation to avoid repeated regex parsing.
   */
  public double getDrillRadius() {
    if (this.explicitDrillRadius != null) {
      return this.explicitDrillRadius;
    }
    if (cachedDrillRadius != null) {
      return cachedDrillRadius;
    }
    double result;
    if (name != null) {
      int colonIndex = name.indexOf(':');
      if (colonIndex >= 0) {
        int underscoreIndex = name.indexOf('_', colonIndex);
        String drillStr;
        if (underscoreIndex > colonIndex) {
          drillStr = name.substring(colonIndex + 1, underscoreIndex);
        } else {
          drillStr = name.substring(colonIndex + 1);
        }
        try {
          drillStr = drillStr.replaceAll("[^0-9.]", "");
          double drillDia = Double.parseDouble(drillStr);
          int lastUnderscore = name.lastIndexOf('_', colonIndex);
          if (lastUnderscore >= 0) {
            String outerStr = name.substring(lastUnderscore + 1, colonIndex);
            double outerDia;
            if (outerStr.contains("x")) {
              String[] parts = outerStr.split("x");
              double w = Double.parseDouble(parts[0].replaceAll("[^0-9.]", ""));
              double h = Double.parseDouble(parts[1].replaceAll("[^0-9.]", ""));
              outerDia = Math.min(w, h);
            } else {
              outerDia = Double.parseDouble(outerStr.replaceAll("[^0-9.]", ""));
            }
            if (outerDia > 0) {
              double actualOuterRadius = getSmallestRadius();
              if (actualOuterRadius > 0) {
                result = actualOuterRadius * (drillDia / outerDia);
                cachedDrillRadius = result;
                return cachedDrillRadius;
              }
            }
          }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
          // Ignore
        }
      }
    }
    // Copper on a single layer of a multi-layer board is a surface-mount pad: nothing is drilled
    // through it, so no hole is inferred from its size when the name carries no drill.
    if (shapes.length > 1 && fromLayer() >= toLayer()) {
      cachedDrillRadius = 0.0;
      return cachedDrillRadius;
    }
    result = getSmallestRadius() * 0.45;
    cachedDrillRadius = result;
    return cachedDrillRadius;
  }

  private double getSmallestRadius() {
    double minRadius = Double.MAX_VALUE;
    for (ConvexShape shape : shapes) {
      if (shape != null) {
        double radius = Math.min(shape.boundingBox().width(), shape.boundingBox().height()) / 2.0;
        if (radius < minRadius) {
          minRadius = radius;
        }
      }
    }
    return minRadius == Double.MAX_VALUE ? 0.0 : minRadius;
  }

  /** Gets the shape of this padstack on the specified layer. */
  public ConvexShape getShape(int layer) {
    if (layer < 0 || layer >= shapes.length) {
      FRLogger.warn("Padstack.get_layer layer out of range");
      return null;
    }
    return shapes[layer];
  }

  /**
   * The exact copper of the round or oval pad on this layer, whose bounding shape is {@link
   * #getShape}; null when the pad on this layer is not one.
   */
  public PadOval getOval(int layer) {
    if (ovals == null || layer < 0 || layer >= ovals.length) {
      return null;
    }
    return ovals[layer];
  }

  /** Sets the exact copper of the round or oval pads, one entry (or null) per layer. */
  public void setOvals(PadOval[] ovals) {
    this.ovals = ovals;
  }

  /** Gets any auxiliary shapes on the specified layer for non-convex custom pads. */
  public ConvexShape[] getAuxiliaryShapes(int layer) {
    if (auxiliaryShapes == null || layer < 0 || layer >= auxiliaryShapes.length) {
      return null;
    }
    return auxiliaryShapes[layer];
  }

  /** Returns whether this padstack has auxiliary shapes on any layer. */
  public boolean hasAuxiliaryShapes() {
    if (auxiliaryShapes == null) {
      return false;
    }
    for (ConvexShape[] aux : auxiliaryShapes) {
      if (aux != null && aux.length > 0) {
        return true;
      }
    }
    return false;
  }

  /** Returns whether this padstack represents non-convex custom pad geometry. */
  public boolean hasNonConvexGeometry() {
    return hasNonConvexGeometry || hasAuxiliaryShapes();
  }

  /** Returns the first layer of this padstack with a shape != null. */
  public int fromLayer() {
    int result = 0;
    while (result < shapes.length && shapes[result] == null) {
      ++result;
    }
    return result;
  }

  /** Returns the last layer of this padstack with a shape != null. */
  public int toLayer() {
    int result = shapes.length - 1;
    while (result >= 0 && shapes[result] == null) {
      --result;
    }
    return result;
  }

  /** Returns the layer count of the board of this padstack. */
  public int boardLayerCount() {
    return shapes.length;
  }

  @Override
  public String toString() {
    return this.name;
  }

  /**
   * Calculates the allowed trace exit directions on a layer. If the length of the pad is smaller
   * than factor times its height, connection also to the long side is allowed.
   */
  public Collection<Direction> getTraceExitDirections(int layer, double factor) {
    Collection<Direction> result = new LinkedList<>();
    if (layer < 0 || layer >= shapes.length) {
      return result;
    }
    ConvexShape currentShape = shapes[layer];
    if (currentShape == null) {
      return result;
    }
    if (!(currentShape instanceof IntBox || currentShape instanceof IntOctagon)) {
      return result;
    }
    IntBox currentBox = currentShape.boundingBox();

    boolean allDirs =
        Math.max(currentBox.width(), currentBox.height())
            < factor * Math.min(currentBox.width(), currentBox.height());

    if (allDirs || currentBox.width() >= currentBox.height()) {
      result.add(Direction.RIGHT);
      result.add(Direction.LEFT);
    }
    if (allDirs || currentBox.width() <= currentBox.height()) {
      result.add(Direction.UP);
      result.add(Direction.DOWN);
    }
    return result;
  }

  @Override
  public void printInfo(ItemInfoPrinter printer, Locale locale) {
    TextManager tm = new TextManager(this.getClass(), locale);

    printer.appendBold(tm.getText("padstack") + " ");
    printer.appendBold(this.name);
    for (int i = 0; i < shapes.length; i++) {
      if (shapes[i] != null) {
        printer.newline();
        printer.indent();
        printer.append(shapes[i], locale);
        printer.append(" " + tm.getText("on_layer") + " ");
        printer.append(padstackList.boardLayerStructure.layers[i].name);
      }
    }
    printer.newline();
  }
}
