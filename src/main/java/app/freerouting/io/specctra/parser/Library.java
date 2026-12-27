package app.freerouting.io.specctra.parser;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.library.Packages;
import app.freerouting.core.library.PadOval;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolygonShape;
import app.freerouting.geometry.planar.Simplex;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.logger.FRLogger;
import java.io.IOException;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;

/** Class for reading and writing library scopes from dsn-files. */
@SuppressWarnings({
  "checkstyle:MissingJavadocMethod",
  "checkstyle:MissingJavadocType",
  "checkstyle:VariableDeclarationUsageDistance"
})
public class Library extends ScopeKeyword {

  /** Creates a new instance of Library. */
  public Library() {
    super("library");
  }

  public static void writeScope(WriteScopeParameter scopeParameter) throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("library");

    if (scopeParameter.board.library.packages != null) {
      for (int i = 1; i <= scopeParameter.board.library.packages.count(); i++) {
        Package.writeScope(scopeParameter, scopeParameter.board.library.packages.get(i));
      }
    }

    if (scopeParameter.board.library.padstacks != null) {
      for (int i = 1; i <= scopeParameter.board.library.padstacks.count(); i++) {
        writePadstackScope(scopeParameter, scopeParameter.board.library.padstacks.get(i));
      }
    }

    scopeParameter.file.endScope();
  }

  public static void writePadstackScope(WriteScopeParameter scopeParameter, Padstack padstack)
      throws IOException {
    // search the layer range of the padstack
    int firstLayerNo = 0;
    while (firstLayerNo < scopeParameter.board.getLayerCount()
        && padstack.getShape(firstLayerNo) == null) {
      ++firstLayerNo;
    }
    int lastLayerNo = scopeParameter.board.getLayerCount() - 1;
    while (lastLayerNo >= 0 && padstack.getShape(lastLayerNo) == null) {
      --lastLayerNo;
    }
    if (firstLayerNo >= scopeParameter.board.getLayerCount() || lastLayerNo < 0) {
      FRLogger.warn(
          "Library.write_padstack_scope: padstack shape not found at '" + padstack.name + "'");
      return;
    }

    scopeParameter.file.startScope();
    scopeParameter.file.write("padstack ");
    scopeParameter.identifierType.write(padstack.name, scopeParameter.file);
    for (int i = firstLayerNo; i <= lastLayerNo; i++) {
      app.freerouting.geometry.planar.Shape currentBoardShape = padstack.getShape(i);
      if (currentBoardShape == null) {
        continue;
      }
      app.freerouting.board.model.structure.Layer boardLayer =
          scopeParameter.board.layerStructure.layers[i];
      final Layer currentLayer = new Layer(boardLayer.name, i, boardLayer.isSignal);
      Shape currentShape =
          scopeParameter.coordinateTransform.boardToDsnRel(currentBoardShape, currentLayer);
      scopeParameter.file.startScope();
      scopeParameter.file.write("shape");
      currentShape.writeScope(scopeParameter.file, scopeParameter.identifierType);
      scopeParameter.file.endScope();
      ConvexShape[] auxShapes = padstack.getAuxiliaryShapes(i);
      if (auxShapes != null) {
        for (ConvexShape aux : auxShapes) {
          if (aux != null) {
            Shape auxDsnShape = scopeParameter.coordinateTransform.boardToDsnRel(aux, currentLayer);
            scopeParameter.file.startScope();
            scopeParameter.file.write("shape");
            auxDsnShape.writeScope(scopeParameter.file, scopeParameter.identifierType);
            scopeParameter.file.endScope();
          }
        }
      }
    }
    if (!padstack.attachAllowed) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(attach off)");
    }
    if (padstack.placedAbsolute) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(absolute on)");
    }
    if (padstack.isMicrovia()) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(type microvia)");
    }
    if (!scopeParameter.compatMode && padstack.explicitDrillRadius != null) {
      scopeParameter.file.newLine();
      double dsnDia =
          scopeParameter.coordinateTransform.boardToDsn(2 * padstack.explicitDrillRadius);
      scopeParameter.file.write(
          "(freerouting_drill_diameter "
              + (dsnDia == (long) dsnDia ? String.valueOf((long) dsnDia) : String.valueOf(dsnDia))
              + ")");
    }
    scopeParameter.file.endScope();
  }

  public static boolean readPadstackScope(
      IJFlexScanner scanner,
      LayerStructure layerStructure,
      CoordinateTransform coordinateTransform,
      Padstacks boardPadstacks) {
    return readPadstackScope(scanner, layerStructure, coordinateTransform, boardPadstacks, null);
  }

  /**
   * Reads a padstack scope. If {@code kicadDsnUnit} is not null, the file was written by KiCad in
   * that unit, and the rounded-rectangle pads of its legacy exporter are corrected (see {@link
   * KiCadRoundRectPad}).
   */
  public static boolean readPadstackScope(
      IJFlexScanner scanner,
      LayerStructure layerStructure,
      CoordinateTransform coordinateTransform,
      Padstacks boardPadstacks,
      Unit kicadDsnUnit) {
    String padstackName;
    boolean isDrilllable = true;
    boolean placedAbsolute = false;
    boolean isMicrovia = false;
    Double drillDiameter = null;
    Collection<Shape> shapeList = new LinkedList<>();
    try {
      Object nextToken = scanner.nextToken();
      if (nextToken instanceof String string) {
        padstackName = string;
        scanner.setScopeIdentifier(padstackName);
      } else {
        FRLogger.warn(
            "Library.read_padstack_scope: unexpected padstack identifier at '"
                + scanner.getScopeIdentifier()
                + "'");
        return false;
      }

      while (nextToken != Keyword.CLOSED_BRACKET) {
        Object prevToken = nextToken;
        nextToken = scanner.nextToken();
        if (nextToken == null) {
          FRLogger.warn(
              "Library.read_padstack_scope: unexpected end of file at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return false;
        }
        if (prevToken == Keyword.OPEN_BRACKET) {
          if (nextToken == Keyword.SHAPE) {
            Shape currentShape = Shape.readScope(scanner, layerStructure);
            if (currentShape != null) {
              if (kicadDsnUnit != null) {
                currentShape =
                    KiCadRoundRectPad.correct(
                        padstackName, currentShape, kicadDsnUnit, coordinateTransform);
              }
              shapeList.add(currentShape);
            }
            // overread the closing bracket and unknown scopes.
            Object currentNextToken = scanner.nextToken();
            while (currentNextToken == Keyword.OPEN_BRACKET) {
              ScopeKeyword.skipScope(scanner);
              currentNextToken = scanner.nextToken();
            }
            if (currentNextToken != Keyword.CLOSED_BRACKET) {
              FRLogger.warn(
                  "Library.read_padstack_scope: closing bracket expected at '"
                      + scanner.getScopeIdentifier()
                      + "'");
              return false;
            }
          } else if (nextToken == Keyword.ATTACH) {
            isDrilllable = DsnFile.readOnOffScope(scanner);
          } else if (nextToken == Keyword.ABSOLUTE) {
            placedAbsolute = DsnFile.readOnOffScope(scanner);
          } else if (nextToken == Keyword.TYPE) {
            Object typeToken = scanner.nextToken();
            if (typeToken instanceof String typeStr && "microvia".equalsIgnoreCase(typeStr)) {
              isMicrovia = true;
            }
            while (typeToken != null && typeToken != Keyword.CLOSED_BRACKET) {
              typeToken = scanner.nextToken();
            }
          } else if ("freerouting_drill_diameter".equals(nextToken)) {
            Object diaToken = scanner.nextToken();
            double diameter = Double.NaN;
            if (diaToken instanceof Integer intVal) {
              diameter = intVal.doubleValue();
            } else if (diaToken instanceof Double doubleVal) {
              diameter = doubleVal;
            } else if (diaToken instanceof Float floatVal) {
              diameter = floatVal.doubleValue();
            }
            if (!Double.isFinite(diameter)
                || diameter < 0
                || scanner.nextToken() != Keyword.CLOSED_BRACKET) {
              FRLogger.warn("Invalid native drill diameter in padstack '" + padstackName + "'");
              return false;
            }
            drillDiameter = diameter;
          } else {
            ScopeKeyword.skipScope(scanner);
          }
        }
      }
    } catch (IOException e) {
      FRLogger.error("Library.read_padstack_scope: IO error scanning file", e);
      return false;
    }
    app.freerouting.core.library.Padstack existingPadstack = boardPadstacks.get(padstackName);
    if (existingPadstack != null && padstackName.equals(existingPadstack.name)) {
      // Padstack exists already (differing only in case is treated as a separate padstack)
      return true;
    }
    if (shapeList.isEmpty()) {
      FRLogger.warn(
          "Library.read_padstack_scope: shape not found for padstack with name '"
              + padstackName
              + "'");
      return true;
    }
    boolean[] isGenericDefault = new boolean[layerStructure.layers.length];
    java.util.List<java.util.List<ConvexShape>> layerPieces =
        new java.util.ArrayList<>(layerStructure.layers.length);
    for (int i = 0; i < layerStructure.layers.length; i++) {
      layerPieces.add(new java.util.ArrayList<>());
    }

    // The exact copper of round and oval pads, by the piece that bounds it.
    java.util.Map<ConvexShape, PadOval> ovalOfPiece = new java.util.IdentityHashMap<>();
    for (Shape padShape : shapeList) {
      app.freerouting.geometry.planar.Shape currentShape =
          padShape.transformToBoardRel(coordinateTransform);
      java.util.List<ConvexShape> pieces = new java.util.ArrayList<>();

      if (currentShape instanceof ConvexShape shape1) {
        pieces.add(shape1);
        if (padShape instanceof PolygonPath path) {
          PadOval oval = path.padOvalRel(coordinateTransform);
          if (oval != null) {
            ovalOfPiece.put(shape1, oval);
          }
        }
      } else {
        TileShape[] convexPieces = null;
        if (currentShape instanceof PolygonShape shape) {
          convexPieces = shape.splitToConvex();
        } else if (currentShape != null) {
          convexPieces = currentShape.splitToConvex();
        }

        if (convexPieces != null && convexPieces.length > 0) {
          for (TileShape piece : convexPieces) {
            ConvexShape convexPiece = piece;
            if (convexPiece instanceof Simplex simplex) {
              convexPiece = simplex.simplify();
            }
            pieces.add(convexPiece);
          }
        } else {
          if (currentShape instanceof PolygonShape shape) {
            currentShape = shape.convexHull();
          }
          TileShape[] fallback = currentShape != null ? currentShape.splitToConvex() : null;
          if (fallback != null && fallback.length != 1) {
            FRLogger.warn(
                "Library.read_padstack_scope: convex shape expected at '"
                    + scanner.getScopeIdentifier()
                    + "'");
          }
          ConvexShape fallbackShape =
              (fallback != null && fallback.length > 0) ? fallback[0] : null;
          if (fallbackShape instanceof Simplex simplex) {
            fallbackShape = simplex.simplify();
          }
          if (fallbackShape != null) {
            pieces.add(fallbackShape);
          }
        }
      }

      // Enlarge 1D/0D shapes to at least dimension 2 if needed
      java.util.List<ConvexShape> validatedPieces = new java.util.ArrayList<>(pieces.size());
      for (ConvexShape p : pieces) {
        if (p != null) {
          if (p.dimension() < 2) {
            FRLogger.warn(
                "Library.read_padstack_scope: the shape of padstack '"
                    + padstackName
                    + "' is not an area. We will enlarge it as a workaround, but it may "
                    + "result in unintended consequences.");
            p = p.offset(1);
          }
          if (p.dimension() >= 2) {
            validatedPieces.add(p);
          }
        }
      }

      if (padShape.layer == Layer.PCB || padShape.layer == Layer.SIGNAL) {
        for (int l = 0; l < layerStructure.layers.length; l++) {
          if (isGenericDefault[l]) {
            layerPieces.get(l).addAll(validatedPieces);
          } else if (layerPieces.get(l).isEmpty()) {
            layerPieces.get(l).addAll(validatedPieces);
            isGenericDefault[l] = true;
          } else {
            layerPieces.get(l).addAll(validatedPieces);
          }
        }
      } else {
        int shapeLayer = layerStructure.getNo(padShape.layer.name);
        if (shapeLayer < 0 || shapeLayer >= layerStructure.layers.length) {
          FRLogger.warn(
              "Library.read_padstack_scope: layer number found at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return false;
        }
        if (isGenericDefault[shapeLayer]) {
          layerPieces.get(shapeLayer).clear();
          isGenericDefault[shapeLayer] = false;
        }
        layerPieces.get(shapeLayer).addAll(validatedPieces);
      }
    }

    ConvexShape[] padstackShapes = new ConvexShape[layerStructure.layers.length];
    ConvexShape[][] auxiliaryShapes = new ConvexShape[layerStructure.layers.length][];
    PadOval[] ovals = new PadOval[layerStructure.layers.length];
    boolean hasOvals = false;
    boolean hasNonConvex = false;

    for (int l = 0; l < layerStructure.layers.length; l++) {
      java.util.List<ConvexShape> pieces = layerPieces.get(l);
      if (pieces.isEmpty()) {
        continue;
      }
      if (pieces.size() == 1) {
        padstackShapes[l] = pieces.get(0);
        ovals[l] = ovalOfPiece.get(pieces.get(0));
        hasOvals |= ovals[l] != null;
      } else {
        hasNonConvex = true;
        FRLogger.warn(
            "Library.read_padstack_scope: Padstack '"
                + padstackName
                + "' contains non-convex custom geometry ("
                + pieces.size()
                + " convex tiles on layer "
                + l
                + "). Decomposing into primary core pin and auxiliary copper obstacles.");

        int coreIndex = -1;
        for (int p = 0; p < pieces.size(); p++) {
          if (pieces.get(p).contains(Point.ZERO)) {
            coreIndex = p;
            break;
          }
        }
        if (coreIndex < 0) {
          double maxArea = -1;
          for (int p = 0; p < pieces.size(); p++) {
            double area = pieces.get(p).area();
            if (area > maxArea) {
              maxArea = area;
              coreIndex = p;
            }
          }
        }
        if (coreIndex < 0) {
          coreIndex = 0;
        }

        padstackShapes[l] = pieces.get(coreIndex);
        ConvexShape[] aux = new ConvexShape[pieces.size() - 1];
        int auxIdx = 0;
        for (int p = 0; p < pieces.size(); p++) {
          if (p != coreIndex) {
            aux[auxIdx++] = pieces.get(p);
          }
        }
        auxiliaryShapes[l] = aux;
      }
    }

    Padstack padstack =
        boardPadstacks.add(
            padstackName, padstackShapes, auxiliaryShapes, isDrilllable, placedAbsolute);
    if (drillDiameter != null) {
      padstack.explicitDrillRadius = coordinateTransform.dsnToBoard(drillDiameter) / 2.0;
    }
    if (hasNonConvex) {
      padstack.hasNonConvexGeometry = true;
    }
    if (hasOvals) {
      padstack.setOvals(ovals);
    }
    // Keep compatibility with legacy Specctra DSNs that denote adjacent-layer laser microvias
    // by padstack name prefix rather than an explicit "(type microvia)" token.
    String lowerName = padstackName.toLowerCase(java.util.Locale.ROOT);
    if ((isMicrovia || lowerName.startsWith("uvia") || lowerName.startsWith("microvia"))
        && padstack.toLayer() - padstack.fromLayer() == 1) {
      padstack.setMicrovia(true);
    }
    return true;
  }

  @Override
  public boolean readScope(ReadScopeParameter scopeParameter) {
    RoutingBoard board = scopeParameter.boardHandling.getRoutingBoard();
    board.library.padstacks =
        new Padstacks(scopeParameter.boardHandling.getRoutingBoard().layerStructure);
    Collection<Package> packageList = new LinkedList<>();
    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      try {
        nextToken = scopeParameter.scanner.nextToken();
      } catch (IOException e) {
        FRLogger.error("Library.read_scope: IO error scanning file", e);
        return false;
      }
      if (nextToken == null) {
        FRLogger.warn(
            "Library.read_scope: unexpected end of file at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      if (nextToken == CLOSED_BRACKET) {
        // end of scope
        break;
      }
      if (prevToken == OPEN_BRACKET) {
        if (nextToken == Keyword.PADSTACK) {
          if (!readPadstackScope(
              scopeParameter.scanner,
              scopeParameter.layerStructure,
              scopeParameter.coordinateTransform,
              board.library.padstacks,
              isKiCad(scopeParameter) ? scopeParameter.unit : null)) {
            return false;
          }
        } else if (nextToken == Keyword.IMAGE) {
          Package currentPackage =
              Package.readScope(scopeParameter.scanner, scopeParameter.layerStructure);
          if (currentPackage == null) {
            return false;
          }
          packageList.add(currentPackage);
        } else {
          skipScope(scopeParameter.scanner);
        }
      }
    }

    // Create the library packages on the board
    board.library.packages = new Packages(board.library.padstacks);
    for (Package currentPackage : packageList) {
      app.freerouting.core.library.Package.Pin[] pins =
          new app.freerouting.core.library.Package.Pin[currentPackage.pinInfoArr.length];
      for (int i = 0; i < pins.length; i++) {
        Package.PinInfo pinInfo = currentPackage.pinInfoArr[i];
        var exactRel = scopeParameter.coordinateTransform.dsnToBoardRel(pinInfo.relCoor);
        Padstack boardPadstack = board.library.padstacks.get(pinInfo.padstackName);
        if (boardPadstack == null && pinInfo.padstackName != null) {
          boardPadstack =
              board.library.padstacks.get(pinInfo.padstackName.replaceAll("\\.\\d+", ""));
        }
        if (boardPadstack == null) {
          FRLogger.warn(
              "Library.read_scope: board padstack '"
                  + pinInfo.padstackName
                  + "' not found at '"
                  + scopeParameter.scanner.getScopeIdentifier()
                  + "'");
          return false;
        }
        pins[i] =
            new app.freerouting.core.library.Package.Pin(
                pinInfo.pinName, boardPadstack.id, exactRel, pinInfo.rotation);
      }
      app.freerouting.geometry.planar.Shape[] outlines =
          new app.freerouting.geometry.planar.Shape[currentPackage.outline.size()];
      double[] outlineWidths = new double[currentPackage.outline.size()];
      boolean[] outlineIsClosed = new boolean[currentPackage.outline.size()];

      Iterator<Shape> it3 = currentPackage.outline.iterator();
      for (int i = 0; i < outlines.length; i++) {
        Shape currentShape = it3.next();
        if (currentShape != null) {
          outlines[i] = currentShape.transformToBoardRel(scopeParameter.coordinateTransform);
          if (currentShape instanceof Path path) {
            outlineWidths[i] = path.width;
            double[] coords = path.coordinateArr;
            if (coords.length >= 4) {
              outlineIsClosed[i] =
                  coords[0] == coords[coords.length - 2] && coords[1] == coords[coords.length - 1];
            }
          } else {
            outlineWidths[i] = 0.0;
            outlineIsClosed[i] = true; // Non-path shapes (polygons/rects) are closed
          }
        } else {
          FRLogger.warn(
              "Library.read_scope: outline shape is null at '"
                  + scopeParameter.scanner.getScopeIdentifier()
                  + "'");
        }
      }
      generateMissingKeepoutNames("keepout_", currentPackage.keepouts);
      generateMissingKeepoutNames("via_keepout_", currentPackage.viaKeepouts);
      generateMissingKeepoutNames("place_keepout_", currentPackage.placeKeepouts);
      app.freerouting.core.library.Package.Keepout[] keepouts =
          new app.freerouting.core.library.Package.Keepout[currentPackage.keepouts.size()];
      Iterator<Shape.ReadAreaScopeResult> it2 = currentPackage.keepouts.iterator();
      for (int i = 0; i < keepouts.length; i++) {
        Shape.ReadAreaScopeResult currentKeepout = it2.next();
        final Layer currentLayer = currentKeepout.shapeList.iterator().next().layer;
        Area currentArea =
            Shape.transformAreaToBoardRel(
                currentKeepout.shapeList, scopeParameter.coordinateTransform);
        keepouts[i] =
            new app.freerouting.core.library.Package.Keepout(
                currentKeepout.areaName, currentArea, currentLayer.no);
      }
      app.freerouting.core.library.Package.Keepout[] viaKeepouts =
          new app.freerouting.core.library.Package.Keepout[currentPackage.viaKeepouts.size()];
      it2 = currentPackage.viaKeepouts.iterator();
      for (int i = 0; i < viaKeepouts.length; i++) {
        Shape.ReadAreaScopeResult currentKeepout = it2.next();
        final Layer currentLayer = (currentKeepout.shapeList.iterator().next()).layer;
        Area currentArea =
            Shape.transformAreaToBoardRel(
                currentKeepout.shapeList, scopeParameter.coordinateTransform);
        viaKeepouts[i] =
            new app.freerouting.core.library.Package.Keepout(
                currentKeepout.areaName, currentArea, currentLayer.no);
      }
      app.freerouting.core.library.Package.Keepout[] placeKeepoutArr =
          new app.freerouting.core.library.Package.Keepout[currentPackage.placeKeepouts.size()];
      it2 = currentPackage.placeKeepouts.iterator();
      for (int i = 0; i < placeKeepoutArr.length; i++) {
        Shape.ReadAreaScopeResult currentKeepout = it2.next();
        final Layer currentLayer = (currentKeepout.shapeList.iterator().next()).layer;
        Area currentArea =
            Shape.transformAreaToBoardRel(
                currentKeepout.shapeList, scopeParameter.coordinateTransform);
        placeKeepoutArr[i] =
            new app.freerouting.core.library.Package.Keepout(
                currentKeepout.areaName, currentArea, currentLayer.no);
      }
      board.library.packages.add(
          currentPackage.name != null ? currentPackage.name : "Package",
          pins,
          outlines,
          outlineWidths,
          outlineIsClosed,
          keepouts,
          viaKeepouts,
          placeKeepoutArr,
          currentPackage.isFront);
    }
    return true;
  }

  private static boolean isKiCad(ReadScopeParameter scopeParameter) {
    return scopeParameter.hostCad != null
        && scopeParameter.hostCad.toLowerCase(java.util.Locale.ROOT).contains("kicad");
  }

  private void generateMissingKeepoutNames(
      String keepoutType, Collection<Shape.ReadAreaScopeResult> keepoutList) {
    boolean allNamesExisting = true;
    for (Shape.ReadAreaScopeResult currentKeepout : keepoutList) {
      if (currentKeepout.areaName == null) {
        allNamesExisting = false;
        break;
      }
    }
    if (allNamesExisting) {
      return;
    }
    // generate names
    int currentNameIndex = 1;
    for (Shape.ReadAreaScopeResult currentKeepout : keepoutList) {
      currentKeepout.areaName = keepoutType + currentNameIndex;
      ++currentNameIndex;
    }
  }
}
