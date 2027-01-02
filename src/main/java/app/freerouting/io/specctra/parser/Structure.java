package app.freerouting.io.specctra.parser;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ComponentObstacleArea;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.state.Communication;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.library.BoardLibrary;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.IdentifierType;
import app.freerouting.datastructures.IndentFileWriter;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.datastructures.UndoableObjects.Storable;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Limits;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DefaultItemClearanceClasses;
import app.freerouting.rules.DefaultItemClearanceClasses.ItemClass;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetMeanderConstraint;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Class for reading and writing structure scopes from dsn-files. */
@SuppressWarnings({
  "checkstyle:MissingJavadocMethod",
  "checkstyle:MissingJavadocType",
  "checkstyle:VariableDeclarationUsageDistance"
})
public class Structure extends ScopeKeyword {

  /** Creates a new instance of Structure. */
  public Structure() {
    super("structure");
  }

  public static void writeScope(WriteScopeParameter scopeParameter) throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("structure");

    // write the layer structure
    writeLayers(scopeParameter);

    // write the boundaries
    writeBoundaries(scopeParameter);

    // write the routing vias
    writeViaPadstacks(
        scopeParameter.board.library, scopeParameter.file, scopeParameter.identifierType);

    // write the rules
    writeDefaultRules(scopeParameter);

    // write the snap angles
    writeSnapAngle(scopeParameter.file, scopeParameter.board.rules.getTraceAngleRestriction());

    // write the control scope
    writeControlScope(scopeParameter.board.rules, scopeParameter.file);

    if (scopeParameter.autorouteSettings != null) {
      // write the auto-route settings
      AutorouteSettings.writeScope(
          scopeParameter.file,
          scopeParameter.autorouteSettings,
          scopeParameter.board.layerStructure,
          scopeParameter.identifierType);
    }

    // write the conduction areas
    writeConductionAreas(scopeParameter);

    // write the keepouts
    writeKeepouts(scopeParameter);

    scopeParameter.file.endScope();
  }

  private static void writeConductionAreas(WriteScopeParameter scopeParameter) throws IOException {
    Storable currentObject;
    Iterator<UndoableObjects.UndoableObjectNode> it =
        scopeParameter.board.itemList.startReadObject();
    for (; ; ) {
      currentObject = scopeParameter.board.itemList.readObject(it);
      if (currentObject == null) {
        break;
      }
      if (!(currentObject instanceof ConductionArea currentArea)) {
        continue;
      }
      if (scopeParameter.board.layerStructure.layers[currentArea.getLayer()].isSignal) {
        // These conduction areas are written in the wiring scope.
        continue;
      }
      Plane.writeScope(scopeParameter, currentArea);
    }
  }

  private static void writeKeepouts(WriteScopeParameter scopeParameter) throws IOException {
    Storable currentObject;
    Iterator<UndoableObjects.UndoableObjectNode> it =
        scopeParameter.board.itemList.startReadObject();
    for (; ; ) {
      currentObject = scopeParameter.board.itemList.readObject(it);
      if (currentObject == null) {
        break;
      }
      if (!(currentObject instanceof ObstacleArea currentKeepout)) {
        continue;
      }
      if (currentKeepout.getComponentId() != 0) {
        // keepouts belonging to a component are not written individually.
        continue;
      }
      if (currentKeepout.name != null && currentKeepout.name.endsWith("_aux")) {
        // auxiliary companion tiles generated for custom padstacks are not standalone keepouts
        continue;
      }
      if (currentKeepout instanceof ConductionArea) {
        // conduction area will be written later.
        continue;
      }
      writeKeepoutScope(scopeParameter, currentKeepout);
    }
  }

  private static void writeBoundaries(WriteScopeParameter scopeParameter) throws IOException {
    // write the bounding box
    scopeParameter.file.startScope();
    scopeParameter.file.write("boundary");
    IntBox bounds = scopeParameter.board.getBoundingBox();
    double[] rectCoor = scopeParameter.coordinateTransform.boardToDsn(bounds);
    Rectangle boundingRectangle = new Rectangle(Layer.PCB, rectCoor);
    boundingRectangle.writeScope(scopeParameter.file, scopeParameter.identifierType);
    scopeParameter.file.endScope();
    // lookup the outline in the board
    Storable currentObject;
    Iterator<UndoableObjects.UndoableObjectNode> it =
        scopeParameter.board.itemList.startReadObject();
    for (; ; ) {
      currentObject = scopeParameter.board.itemList.readObject(it);
      if (currentObject == null) {
        break;
      }
      if (currentObject instanceof BoardOutline) {
        break;
      }
    }
    if (currentObject == null) {
      FRLogger.warn("Structure.write_scope: board outline not found");
      return;
    }
    BoardOutline outline = (BoardOutline) currentObject;

    // write the outline
    for (int i = 0; i < outline.shapeCount(); i++) {
      Shape outlineShape =
          scopeParameter.coordinateTransform.boardToDsn(outline.getShape(i), Layer.SIGNAL);
      scopeParameter.file.startScope();
      scopeParameter.file.write("boundary");
      outlineShape.writeScope(scopeParameter.file, scopeParameter.identifierType);
      scopeParameter.file.endScope();
    }
  }

  static void writeLayers(WriteScopeParameter scopeParameter) throws IOException {
    for (int i = 0; i < scopeParameter.board.layerStructure.layers.length; i++) {
      boolean writeLayerRule =
          scopeParameter.board.rules.getDefaultNetClass().getTraceHalfWidth(i)
                  != scopeParameter.board.rules.getDefaultNetClass().getTraceHalfWidth(0)
              || !clearanceEquals(scopeParameter.board.rules.clearanceMatrix, i, 0);
      Layer.writeScope(scopeParameter, i, writeLayerRule);
    }
  }

  static void writeDefaultRules(WriteScopeParameter scopeParameter) throws IOException {
    // write the default rule using 0 as default layer.
    Rule.writeDefaultRule(scopeParameter, 0);
  }

  private static void writeViaPadstacks(
      BoardLibrary library, IndentFileWriter file, IdentifierType identifierType)
      throws IOException {
    file.newLine();
    file.write("(via");
    for (int i = 0; i < library.viaPadstackCount(); i++) {
      Padstack currentPadstack = library.getViaPadstack(i);
      if (currentPadstack != null) {
        file.write(" ");
        identifierType.write(currentPadstack.name, file);
      } else {
        FRLogger.warn("Structure.write_via_padstacks: padstack is null");
      }
    }
    file.write(")");
  }

  private static void writeControlScope(BoardRules rules, IndentFileWriter file)
      throws IOException {
    file.startScope();
    file.write("control");
    file.newLine();
    file.write("(via_at_smd ");
    boolean viaAtSmdAllowed = false;
    for (int i = 0; i < rules.viaInfos.count(); i++) {
      if (rules.viaInfos.get(i).attachSmdAllowed()) {
        viaAtSmdAllowed = true;
        break;
      }
    }
    if (viaAtSmdAllowed) {
      file.write("on)");
    } else {
      file.write("off)");
    }
    file.endScope();
  }

  private static void writeKeepoutScope(WriteScopeParameter scopeParameter, ObstacleArea keepout)
      throws IOException {
    Area keepoutArea = keepout.getArea();
    int layerIndex = keepout.getLayer();
    app.freerouting.board.model.structure.Layer boardLayer =
        scopeParameter.board.layerStructure.layers[layerIndex];
    final Layer keepoutLayer = new Layer(boardLayer.name, layerIndex, boardLayer.isSignal);
    app.freerouting.geometry.planar.Shape boundaryShape;
    app.freerouting.geometry.planar.Shape[] holes;
    if (keepoutArea instanceof app.freerouting.geometry.planar.Shape shape) {
      boundaryShape = shape;
      holes = new app.freerouting.geometry.planar.Shape[0];
    } else {
      boundaryShape = keepoutArea.getBorder();
      holes = keepoutArea.getHoles();
    }
    scopeParameter.file.startScope();
    if (keepout instanceof ViaObstacleArea) {
      scopeParameter.file.write("via_keepout");
    } else if (keepout instanceof WireObstacleArea) {
      scopeParameter.file.write("wire_keepout");
    } else if (keepout instanceof ComponentObstacleArea) {
      scopeParameter.file.write("place_keepout");
    } else {
      scopeParameter.file.write("keepout");
    }
    Shape dsnShape = scopeParameter.coordinateTransform.boardToDsn(boundaryShape, keepoutLayer);
    if (dsnShape != null) {
      dsnShape.writeScope(scopeParameter.file, scopeParameter.identifierType);
    }
    for (int i = 0; i < holes.length; i++) {
      Shape dsnHole = scopeParameter.coordinateTransform.boardToDsn(holes[i], keepoutLayer);
      dsnHole.writeHoleScope(scopeParameter.file, scopeParameter.identifierType);
    }
    // write clearance class if it's defined for this keepout area.
    if (keepout.clearanceClassIndex() > 0) {
      // skip it if it's the default clearance class.
      String clearanceName =
          scopeParameter.board.rules.clearanceClassExportName(keepout.clearanceClassIndex());

      if (!"default".equals(clearanceName)) {
        Rule.writeItemClearanceClass(
            clearanceName, scopeParameter.file, scopeParameter.identifierType);
      }
    }
    scopeParameter.file.endScope();
  }

  private static boolean readBoundaryScope(
      IJFlexScanner scanner, BoardConstructionInfo boardConstructionInfo) {
    Shape currentShape = Shape.readScope(scanner, null);
    try {
      Object prevToken = null;
      for (; ; ) {
        Object nextToken = scanner.nextToken();
        if (nextToken == Keyword.CLOSED_BRACKET) {
          break;
        }
        if (prevToken == Keyword.OPEN_BRACKET) {
          if (nextToken == Keyword.CLEARANCE_CLASS) {
            boardConstructionInfo.outlineClearanceClassName = DsnFile.readStringScope(scanner);
          } else {
            Shape additionalShape = Shape.readScopeFromKeyword(scanner, nextToken, null);
            addBoundaryShape(boardConstructionInfo, additionalShape);
          }
        }
        prevToken = nextToken;
      }
    } catch (IOException e) {
      FRLogger.error("Structure.read_boundary_scope: IO error scanning file", e);
      return false;
    }
    if (currentShape == null) {
      FRLogger.warn(
          "Structure.read_boundary_scope: shape is null at '" + scanner.getScopeIdentifier() + "'");
      return true;
    }
    addBoundaryShape(boardConstructionInfo, currentShape);
    return true;
  }

  private static void addBoundaryShape(BoardConstructionInfo boardConstructionInfo, Shape shape) {
    if (shape == null) {
      return;
    }
    if (shape instanceof PolylinePath || shape instanceof PolygonPath) {
      boardConstructionInfo.outlineShapes.add(shape);
      return;
    }
    if (shape.layer == Layer.PCB) {
      if (boardConstructionInfo.boundingShape == null) {
        boardConstructionInfo.boundingShape = shape;
      } else {
        boardConstructionInfo.outlineShapes.add(shape);
      }
    } else if (shape.layer == Layer.SIGNAL) {
      boardConstructionInfo.outlineShapes.add(shape);
    } else {
      FRLogger.warn("Structure.add_boundary_shape: unexpected layer at boundary");
    }
  }

  static boolean readLayerScope(
      IJFlexScanner scanner, BoardConstructionInfo boardConstructionInfo, String stringQuote) {
    try {
      boolean layerOk = true;
      boolean isSignal = true;
      Double zMm = null;

      String layerString = scanner.nextString();

      Collection<String> netNames = new LinkedList<>();
      Object nextToken = scanner.nextToken();
      while (nextToken != Keyword.CLOSED_BRACKET) {
        if (nextToken != Keyword.OPEN_BRACKET) {
          FRLogger.warn(
              "Structure.read_layer_scope: ( expected at '" + scanner.getScopeIdentifier() + "'");
          return false;
        }
        nextToken = scanner.nextToken();
        if (nextToken == Keyword.TYPE) {
          nextToken = scanner.nextToken();
          if (nextToken == Keyword.POWER) {
            isSignal = false;
          } else if ((nextToken != Keyword.SIGNAL)
              && (!Objects.equals(nextToken.toString(), Keyword.JUMPER.getName()))) {
            if (nextToken instanceof String) {
              FRLogger.error(
                  "Structure.read_layer_scope: the layer '"
                      + layerString
                      + "' has an unknown layer type '"
                      + nextToken
                      + "'",
                  null);
            } else {
              FRLogger.warn(
                  "Structure.read_layer_scope: the layer '"
                      + layerString
                      + "' has an unknown layer type at '"
                      + scanner.getScopeIdentifier()
                      + "'");
            }
            layerOk = false;
          }
          nextToken = scanner.nextToken();
          if (nextToken != Keyword.CLOSED_BRACKET) {
            FRLogger.warn(
                "Structure.read_layer_scope: ) expected at '" + scanner.getScopeIdentifier() + "'");
            return false;
          }
        } else if (nextToken == Keyword.RULE) {
          Collection<Rule> currentRules = Rule.readScope(scanner);
          boardConstructionInfo.layerDependentRules.add(new LayerRule(layerString, currentRules));
        } else if (nextToken == Keyword.USE_NET) {
          for (; ; ) {
            scanner.yybegin(SpecctraDsnStreamReader.NAME);
            nextToken = scanner.nextToken();
            if (nextToken == Keyword.CLOSED_BRACKET) {
              break;
            }
            if (nextToken instanceof String string) {
              netNames.add(string);
            } else {
              FRLogger.warn(
                  "Structure.read_layer_scope: string expected at '"
                      + scanner.getScopeIdentifier()
                      + "'");
            }
          }
        } else if (Keyword.matches(nextToken, Keyword.PROPERTY)) {
          Double parsedZ = readLayerPropertyScope(scanner);
          if (parsedZ != null) {
            zMm = parsedZ;
          }
        } else {
          skipScope(scanner);
        }
        nextToken = scanner.nextToken();
      }
      if (layerOk) {
        final Layer currentLayer =
            new Layer(layerString, boardConstructionInfo.foundLayerCount, isSignal, netNames, zMm);
        boardConstructionInfo.layerInfo.add(currentLayer);
        ++boardConstructionInfo.foundLayerCount;
      }
    } catch (IOException e) {
      FRLogger.error("Layer.read_scope: IO error scanning file", e);
      return false;
    }
    return true;
  }

  private static Double readLayerPropertyScope(IJFlexScanner scanner) throws IOException {
    Double zMm = null;
    Object nextToken = scanner.nextToken();
    while (nextToken != Keyword.CLOSED_BRACKET) {
      if (nextToken == null) {
        return zMm;
      }
      if (nextToken == Keyword.OPEN_BRACKET) {
        Object propToken = scanner.nextToken();
        if (Keyword.matches(propToken, Keyword.Z_MM)) {
          Object valueToken = scanner.nextToken();
          if (valueToken == Keyword.CLOSED_BRACKET) {
            FRLogger.warn(
                "Structure.readLayerPropertyScope: missing z_mm value at '"
                    + scanner.getScopeIdentifier()
                    + "'");
          } else {
            Double parsed = Circuit.parseDouble(valueToken);
            if (parsed != null && Double.isFinite(parsed)) {
              zMm = parsed;
            } else {
              FRLogger.warn(
                  "Structure.readLayerPropertyScope: invalid z_mm value '"
                      + valueToken
                      + "' at '"
                      + scanner.getScopeIdentifier()
                      + "'");
            }
            if (valueToken == Keyword.OPEN_BRACKET) {
              skipScope(scanner);
            }
            Object closeToken = scanner.nextToken();
            if (closeToken != Keyword.CLOSED_BRACKET) {
              FRLogger.warn(
                  "Structure.readLayerPropertyScope: ) expected at '"
                      + scanner.getScopeIdentifier()
                      + "'");
              if (closeToken == Keyword.OPEN_BRACKET) {
                skipScope(scanner);
              }
              skipScope(scanner);
            }
          }
        } else if (propToken != Keyword.CLOSED_BRACKET) {
          skipScope(scanner);
        }
      }
      nextToken = scanner.nextToken();
    }
    return zMm;
  }

  static Collection<String> readViaPadstacks(IJFlexScanner scanner) {
    try {
      Collection<String> normalVias = new LinkedList<>();
      Collection<String> spareVias = new LinkedList<>();
      for (; ; ) {
        Object nextToken = scanner.nextToken();
        if (nextToken == Keyword.CLOSED_BRACKET) {
          break;
        }
        if (nextToken == Keyword.OPEN_BRACKET) {
          nextToken = scanner.nextToken();
          if (nextToken == Keyword.SPARE) {
            spareVias = readViaPadstacks(scanner);
          } else {
            skipScope(scanner);
          }
        } else if (nextToken instanceof String string) {
          normalVias.add(string);
        } else {
          FRLogger.warn(
              "Structure.read_via_padstack: String expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
      }
      // add the spare vias to the end of the list
      normalVias.addAll(spareVias);
      return normalVias;
    } catch (IOException e) {
      FRLogger.error("Structure.read_via_padstack: IO error scanning file", e);
      return null;
    }
  }

  private static boolean readControlScope(ReadScopeParameter scopeParameter) {
    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      try {
        nextToken = scopeParameter.scanner.nextToken();
      } catch (IOException e) {
        FRLogger.error("Structure.read_control_scope: IO error scanning file", e);
        return false;
      }
      if (nextToken == null) {
        FRLogger.warn(
            "Structure.read_control_scope: unexpected end of file at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      if (nextToken == CLOSED_BRACKET) {
        // end of scope
        break;
      }
      if (prevToken == OPEN_BRACKET) {
        if (nextToken == Keyword.VIA_AT_SMD) {
          scopeParameter.viaAtSmdAllowed = DsnFile.readOnOffScope(scopeParameter.scanner);
        } else {
          skipScope(scopeParameter.scanner);
        }
      }
    }
    return true;
  }

  public static AngleRestriction readSnapAngle(IJFlexScanner scanner) {
    try {
      Object nextToken = scanner.nextToken();
      AngleRestriction snapAngle;
      if (nextToken == Keyword.NINETY_DEGREE) {
        snapAngle = AngleRestriction.NINETY_DEGREE;
      } else if (nextToken == Keyword.FORTYFIVE_DEGREE) {
        snapAngle = AngleRestriction.FORTYFIVE_DEGREE;
      } else if (nextToken == Keyword.NONE) {
        snapAngle = AngleRestriction.NONE;
      } else {
        FRLogger.warn(
            "Structure.read_snap_angle_scope: unexpected token at '"
                + scanner.getScopeIdentifier()
                + "'");
        return null;
      }
      nextToken = scanner.nextToken();
      if (nextToken != Keyword.CLOSED_BRACKET) {
        FRLogger.warn(
            "Structure.read_selection_layer_scop: closing bracket expected at '"
                + scanner.getScopeIdentifier()
                + "'");
        return null;
      }
      return snapAngle;
    } catch (IOException e) {
      FRLogger.error("Structure.read_snap_angle: IO error scanning file", e);
      return null;
    }
  }

  public static void writeSnapAngle(IndentFileWriter file, AngleRestriction angleRestriction)
      throws IOException {
    file.startScope();
    file.write("snapAngle ");
    file.newLine();

    if (angleRestriction == AngleRestriction.NINETY_DEGREE) {
      file.write("ninety_degree");
    } else if (angleRestriction == AngleRestriction.FORTYFIVE_DEGREE) {
      file.write("fortyfive_degree");
    } else {
      file.write("none");
    }
    file.endScope();
  }

  private static void insertMissingPowerPlanes(
      Collection<Layer> layerInfo,
      NetList netlist,
      BasicBoard board,
      Set<String> layersWithWireCopper) {
    Collection<ConductionArea> conductionAreas = board.getConductionAreas();
    for (Layer currentLayer : layerInfo) {
      if (currentLayer.isSignal || layersWithWireCopper.contains(currentLayer.name)) {
        // a layer whose copper comes from the wiring scope gets its plane there
        continue;
      }
      boolean conductionAreaFound = false;
      for (ConductionArea currentConductionArea : conductionAreas) {
        if (currentConductionArea.getLayer() == currentLayer.no) {
          conductionAreaFound = true;
          break;
        }
      }
      if (!conductionAreaFound && !currentLayer.netNames.isEmpty()) {
        String currentNetName = currentLayer.netNames.iterator().next();
        Net.Id currentNetId = new Net.Id(currentNetName, 1);
        if (!netlist.contains(currentNetId)) {
          Net newNet = netlist.addNet(currentNetId);
          if (newNet != null) {
            board.rules.nets.add(newNet.id.name, newNet.id.subnetNumber, true);
          }
        }
        final app.freerouting.rules.Net currentNet =
            board.rules.nets.get(currentNetId.name, currentNetId.subnetNumber);
        {
          if (currentNet == null) {
            FRLogger.warn(
                "Structure.insert_missing_power_planes: net not found at '"
                    + currentNetId.name
                    + "'");
            continue;
          }
        }
        int[] netNumbers = new int[1];
        netNumbers[0] = currentNet.netNumber;
        board.insertConductionArea(
            board.boundingBox,
            currentLayer.no,
            netNumbers,
            BoardRules.clearanceClassNone(),
            false,
            FixedState.SYSTEM_FIXED);
      }
    }
  }

  /**
   * Calculates shapes in outlineShapes, which are holes in the outline and returns them in the
   * result list.
   */
  private static Collection<PolylineShape> separateHoles(Collection<PolylineShape> outlineShapes) {
    OutlineShape[] shapes = new OutlineShape[outlineShapes.size()];
    Iterator<PolylineShape> it = outlineShapes.iterator();
    for (int i = 0; i < shapes.length; i++) {
      shapes[i] = new OutlineShape(it.next());
    }
    for (int i = 0; i < shapes.length; i++) {
      OutlineShape currentShape = shapes[i];
      for (int j = 0; j < shapes.length; j++) {
        // check if shapes[j] may be contained in shapes[i]
        OutlineShape otherShape = shapes[j];
        if (i == j || otherShape.isHole) {
          continue;
        }
        if (!otherShape.boundingBox.contains(currentShape.boundingBox)) {
          continue;
        }
        currentShape.isHole = otherShape.containsAllCorners(currentShape);
      }
    }
    Collection<PolylineShape> holeList = new LinkedList<>();
    for (int i = 0; i < shapes.length; i++) {
      if (shapes[i].isHole) {
        outlineShapes.remove(shapes[i].shape);
        holeList.add(shapes[i].shape);
      }
    }
    return holeList;
  }

  // Check, if a conduction area is inserted on each plane,
  // and insert evtl. a conduction area

  /** Updates the board rules from the rules read from the dsn file. */
  private static void updateBoardRules(
      ReadScopeParameter scopeParameter,
      BoardConstructionInfo boardConstructionInfo,
      BoardRules boardRules) {
    boolean smdToTurnGapFound = false;
    // update the clearance matrix
    for (Rule currentObject : boardConstructionInfo.defaultRules) {
      if (currentObject instanceof Rule.ClearanceRule currentRule) {
        if (setClearanceRule(
            currentRule,
            -1,
            scopeParameter.coordinateTransform,
            boardRules,
            scopeParameter.stringQuote)) {
          smdToTurnGapFound = true;
        }
      }
    }
    // update width rules
    for (Object currentObject : boardConstructionInfo.defaultRules) {
      if (currentObject instanceof Rule.WidthRule rule) {
        final double wireWidth = rule.value;
        int traceHalfwidth =
            (int) Math.round(scopeParameter.coordinateTransform.dsnToBoard(wireWidth) / 2);
        FRLogger.debug(
            "Set default trace width (all layers): DSN="
                + wireWidth
                + " → board="
                + (traceHalfwidth * 2)
                + " ("
                + (traceHalfwidth * 2 / 40000.0)
                + " mm)");
        boardRules.setDefaultTraceHalfWidths(traceHalfwidth);
      } else if (currentObject instanceof Rule.MeanderRule rule) {
        NetMeanderConstraint currentDefault =
            boardRules.getDefaultMeanderConstraint(MeanderPatternType.SINGLE_TRACK);
        NetMeanderConstraint updated =
            rule.applyTo(currentDefault, scopeParameter.coordinateTransform);
        boardRules.setDefaultMeanderConstraint(MeanderPatternType.SINGLE_TRACK, updated);
      } else if (currentObject instanceof Rule.EffectiveViaLengthRule rule) {
        double viaLen =
            (rule.value > 0.0) ? scopeParameter.coordinateTransform.dsnToBoard(rule.value) : 0.0;
        boardRules.setEffectiveViaLength(viaLen);
      }
    }
    for (LayerRule layerRule : boardConstructionInfo.layerDependentRules) {
      int layerIndex = scopeParameter.layerStructure.getNo(layerRule.layerName);
      if (layerIndex < 0) {
        continue;
      }
      for (Rule currentObject : layerRule.rule) {
        if (currentObject instanceof Rule.WidthRule rule) {
          final double wireWidth = rule.value;
          int traceHalfwidth =
              (int) Math.round(scopeParameter.coordinateTransform.dsnToBoard(wireWidth) / 2);
          boardRules.setDefaultTraceHalfWidth(layerIndex, traceHalfwidth);
        } else if (currentObject instanceof Rule.ClearanceRule currentRule) {
          setClearanceRule(
              currentRule,
              layerIndex,
              scopeParameter.coordinateTransform,
              boardRules,
              scopeParameter.stringQuote);
        }
      }
    }
    if (!smdToTurnGapFound) {
      boardRules.setPinEdgeToTurnDist(boardRules.getMinTraceHalfWidth());
    }
  }

  /**
   * Converts a dsn clearance rule into a board clearance rule. If layerIndex is negative, the rule
   * is set on all layers. Returns true, if the string smd_to_turn_gap was found.
   */
  public static boolean setClearanceRule(
      Rule.ClearanceRule rule,
      int layerIndex,
      CoordinateTransform coordinateTransform,
      BoardRules boardRules,
      String stringQuote) {
    boolean result = false;
    int currentClearance = (int) Math.round(coordinateTransform.dsnToBoard(rule.value));
    if (rule.clearanceClassPairs.isEmpty()) {
      if (layerIndex < 0) {
        boardRules.clearanceMatrix.setDefaultValue(currentClearance);
        FRLogger.debug(
            "Set DEFAULT clearance (all layers): "
                + currentClearance
                + " ("
                + (currentClearance / 40000.0)
                + " mm) from DSN value "
                + rule.value);
      } else {
        boardRules.clearanceMatrix.setDefaultValue(layerIndex, currentClearance);
        FRLogger.debug(
            "Set DEFAULT clearance (layer "
                + layerIndex
                + "): "
                + currentClearance
                + " ("
                + (currentClearance / 40000.0)
                + " mm) from DSN value "
                + rule.value);
      }
      return result;
    }
    if (containsWireClearancePair(rule.clearanceClassPairs)) {
      createDefaultClearanceClasses(boardRules);
    }

    for (String currentString : rule.clearanceClassPairs) {
      if ("smd_to_turn_gap".equalsIgnoreCase(currentString)) {
        boardRules.setPinEdgeToTurnDist(currentClearance);
        result = true;
        continue;
      }
      String[] currentPair = new String[2];
      if (rule.clearanceClassPairs.size() == 2) {
        Iterator<String> iterator = rule.clearanceClassPairs.iterator();
        currentPair[0] = iterator.next();
        currentPair[1] = iterator.next();
        for (int i = 0; i < currentPair.length; i++) {
          currentPair[i] = currentPair[i].replaceAll("[\"]", "");
          if (currentPair[1].startsWith("_")) {
            currentPair[1] = currentPair[1].substring(1);
          }
        }
      } else if (currentString.startsWith(stringQuote)) {
        // split at the second occurrence of stringQuote
        currentString = currentString.substring(stringQuote.length());
        currentPair = currentString.split(stringQuote, 2);
        if (currentPair.length != 2 || !currentPair[1].startsWith("_")) {
          FRLogger.warn("Structure.set_clearance_rule: '_' expected at '" + currentString + "'");
          FRLogger.warn(
              "You probably get this error because your clearance rule name has spaces or "
                  + "special characters in its name. Please change them first, and try again.");
          continue;
        }
        currentPair[1] = currentPair[1].substring(1);
      } else {
        currentPair = currentString.split("_", 2);
        if (currentPair.length != 2) {
          // pairs with more than 1 underline like smd_via_same_net are not implemented
          continue;
        }
      }

      int firstClassNo;
      if ("wire".equals(currentPair[0])) {
        firstClassNo = 1; // default class
      } else {
        firstClassNo = boardRules.clearanceMatrix.getNo(currentPair[0]);
      }
      if (firstClassNo < 0) {
        firstClassNo = appendClearanceClass(boardRules, currentPair[0]);
      }
      int secondClassNo;
      if ("wire".equals(currentPair[1])) {
        secondClassNo = 1; // default class
      } else {
        secondClassNo = boardRules.clearanceMatrix.getNo(currentPair[1]);
      }
      if (secondClassNo < 0) {
        secondClassNo = appendClearanceClass(boardRules, currentPair[1]);
      }
      if (layerIndex < 0) {
        boardRules.clearanceMatrix.setValue(firstClassNo, secondClassNo, currentClearance);
        boardRules.clearanceMatrix.setValue(secondClassNo, firstClassNo, currentClearance);
        FRLogger.debug(
            "Set clearance (all layers): "
                + currentPair[0]
                + "_"
                + currentPair[1]
                + " = "
                + currentClearance
                + " ("
                + (currentClearance / 40000.0)
                + " mm), classes ["
                + firstClassNo
                + ","
                + secondClassNo
                + "]");
      } else {
        boardRules.clearanceMatrix.setValue(
            firstClassNo, secondClassNo, layerIndex, currentClearance);
        boardRules.clearanceMatrix.setValue(
            secondClassNo, firstClassNo, layerIndex, currentClearance);
        FRLogger.debug(
            "Set clearance (layer "
                + layerIndex
                + "): "
                + currentPair[0]
                + "_"
                + currentPair[1]
                + " = "
                + currentClearance
                + " ("
                + (currentClearance / 40000.0)
                + " mm), classes ["
                + firstClassNo
                + ","
                + secondClassNo
                + "]");
      }
    }
    return result;
  }

  static boolean containsWireClearancePair(Collection<String> clearancePairs) {
    for (String currentPair : clearancePairs) {
      if (currentPair.startsWith("wire_") || currentPair.endsWith("_wire")) {
        return true;
      }
    }
    return false;
  }

  private static void createDefaultClearanceClasses(BoardRules boardRules) {
    appendClearanceClass(boardRules, "via");
    appendClearanceClass(boardRules, "smd");
    appendClearanceClass(boardRules, "pin");
    appendClearanceClass(boardRules, "area");
  }

  private static int appendClearanceClass(BoardRules boardRules, String name) {
    boardRules.clearanceMatrix.appendClass(name);
    int result = boardRules.clearanceMatrix.getNo(name);
    NetClass defaultNetClass = boardRules.getDefaultNetClass();
    switch (name) {
      case "via" -> defaultNetClass.defaultItemClearanceClasses.set(ItemClass.VIA, result);
      case "pin" -> defaultNetClass.defaultItemClearanceClasses.set(ItemClass.PIN, result);
      case "smd" -> defaultNetClass.defaultItemClearanceClasses.set(ItemClass.SMD, result);
      case "area" -> defaultNetClass.defaultItemClearanceClasses.set(ItemClass.AREA, result);
      default -> {
        // Ignore unsupported item classes.
      }
    }
    return result;
  }

  /** Returns true, if all clearance values on the 2 input layers are equal. */
  private static boolean clearanceEquals(ClearanceMatrix clMatrix, int layer1, int layer2) {
    if (layer1 == layer2) {
      return true;
    }
    for (int i = 1; i < clMatrix.getClassCount(); i++) {
      for (int j = i; j < clMatrix.getClassCount(); j++) {
        if (clMatrix.getValue(i, j, layer1, false) != clMatrix.getValue(i, j, layer2, false)) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean insertKeepout(
      Shape.ReadAreaScopeResult area,
      ReadScopeParameter scopeParameter,
      KeepoutType keepoutType,
      FixedState fixedState) {
    if (area == null || area.shapeList == null || area.shapeList.isEmpty()) {
      FRLogger.warn("Structure.insert_keepout: area shapeList is empty or null");
      return true;
    }
    Area keepoutArea =
        Shape.transformAreaToBoard(area.shapeList, scopeParameter.coordinateTransform);
    if (keepoutArea == null || keepoutArea.dimension() < 2) {
      // A degenerate keepout (e.g. all polygon vertices identical, exported incorrectly by the EDA
      // tool) cannot be enforced as a routing constraint. The board remains valid — the keepout
      // restriction is simply not applied, making routing more permissive in that area.
      // This is a known export defect in some EDA tools (e.g. KiCad 4.0.7).
      FRLogger.warn(
          "Keepout zone '"
              + area.areaName
              + "' was skipped because its geometry is degenerate "
              + "(e.g. zero-area polygon). This is likely a DSN export issue in your EDA tool. "
              + "The board will be routed without this keepout constraint.");
      return true;
    }
    BasicBoard board = scopeParameter.boardHandling.getRoutingBoard();
    if (board == null) {
      FRLogger.warn("Structure.insert_keepout: board not initialized");
      return false;
    }
    final Layer currentLayer = (area.shapeList.iterator().next()).layer;
    if (currentLayer == Layer.SIGNAL) {
      for (int i = 0; i < board.getLayerCount(); i++) {
        if (scopeParameter.layerStructure.layers[i].isSignal) {
          insertKeepout(
              board,
              keepoutArea,
              i,
              area.clearanceClassName,
              keepoutType,
              fixedState,
              area.areaName);
        }
      }
    } else if (currentLayer.no >= 0) {
      insertKeepout(
          board,
          keepoutArea,
          currentLayer.no,
          area.clearanceClassName,
          keepoutType,
          fixedState,
          area.areaName);
    } else {
      FRLogger.warn(
          "Structure.insert_keepout: unknown layer name at '"
              + scopeParameter.scanner.getScopeIdentifier()
              + "'");
      return false;
    }

    return true;
  }

  private static void insertKeepout(
      BasicBoard board,
      Area area,
      int layer,
      String clearanceClassName,
      KeepoutType keepoutType,
      FixedState fixedState,
      String name) {
    int clearanceClassIndex;
    if (clearanceClassName == null) {
      clearanceClassIndex =
          board
              .rules
              .getDefaultNetClass()
              .defaultItemClearanceClasses
              .get(DefaultItemClearanceClasses.ItemClass.AREA);
    } else {
      clearanceClassIndex = board.rules.clearanceMatrix.getNo(clearanceClassName);
      if (clearanceClassIndex < 0) {
        FRLogger.warn(
            "Keepout.insert_keepout: clearance class not found at '" + clearanceClassName + "'");
        clearanceClassIndex = BoardRules.clearanceClassNone();
      }
    }
    if (keepoutType == KeepoutType.via_keepout && name != null && !name.isEmpty()) {
      board.insertViaObstacle(
          area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, name, fixedState);
    } else if (keepoutType == KeepoutType.via_keepout) {
      board.insertViaObstacle(area, layer, clearanceClassIndex, fixedState);
    } else if (keepoutType == KeepoutType.wire_keepout) {
      board.insertWireObstacle(area, layer, clearanceClassIndex, fixedState);
    } else if (keepoutType == KeepoutType.place_keepout) {
      board.insertComponentObstacle(area, layer, clearanceClassIndex, fixedState);
    } else if (name != null && !name.isEmpty()) {
      board.insertObstacle(
          area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, name, fixedState);
    } else {
      board.insertObstacle(area, layer, clearanceClassIndex, fixedState);
    }
  }

  @Override
  public boolean readScope(ReadScopeParameter scopeParameter) {
    BoardConstructionInfo boardConstructionInfo = new BoardConstructionInfo();

    // If true, components on the back side are rotated before mirroring
    // The correct location is the scope PlaceControl, but Electra writes it here.
    boolean flipStyleRotateFirst = false;

    Collection<Shape.ReadAreaScopeResult> keepoutList = new LinkedList<>();
    Collection<Shape.ReadAreaScopeResult> viaKeepoutList = new LinkedList<>();
    Collection<Shape.ReadAreaScopeResult> wireKeepoutList = new LinkedList<>();
    Collection<Shape.ReadAreaScopeResult> placeKeepoutList = new LinkedList<>();

    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      try {
        nextToken = scopeParameter.scanner.nextToken();
      } catch (IOException e) {
        FRLogger.error("Structure.read_scope: IO error scanning file", e);
        return false;
      }
      if (nextToken == null) {
        FRLogger.warn(
            "Structure.read_scope: unexpected end of file at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      if (nextToken == CLOSED_BRACKET) {
        // end of scope
        break;
      }
      boolean readOk = true;
      if (prevToken == OPEN_BRACKET) {
        if (nextToken == Keyword.BOUNDARY) {
          readBoundaryScope(scopeParameter.scanner, boardConstructionInfo);
        } else if (nextToken == Keyword.LAYER) {
          readOk =
              readLayerScope(
                  scopeParameter.scanner, boardConstructionInfo, scopeParameter.stringQuote);
          if (scopeParameter.layerStructure != null) {
            // correct the layerStructure because another layer isr read
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
        } else if (nextToken == Keyword.VIA) {
          scopeParameter.viaPadstackNames = readViaPadstacks(scopeParameter.scanner);
        } else if (nextToken == Keyword.RULE) {
          boardConstructionInfo.defaultRules.addAll(Rule.readScope(scopeParameter.scanner));
        } else if (nextToken == Keyword.KEEPOUT) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          keepoutList.add(
              Shape.readAreaScope(scopeParameter.scanner, scopeParameter.layerStructure, false));
        } else if (nextToken == Keyword.VIA_KEEPOUT) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          viaKeepoutList.add(
              Shape.readAreaScope(scopeParameter.scanner, scopeParameter.layerStructure, false));
        } else if (nextToken == Keyword.WIRE_KEEPOUT) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          wireKeepoutList.add(
              Shape.readAreaScope(scopeParameter.scanner, scopeParameter.layerStructure, false));
        } else if (nextToken == Keyword.PLACE_KEEPOUT) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          placeKeepoutList.add(
              Shape.readAreaScope(scopeParameter.scanner, scopeParameter.layerStructure, false));
        } else if (nextToken == Keyword.PLANE_SCOPE) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          Keyword.PLANE_SCOPE.readScope(scopeParameter);
        } else if (nextToken == Keyword.AUTOROUTE_SETTINGS) {
          if (scopeParameter.layerStructure == null) {
            scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);
          }
          scopeParameter.autorouteSettings =
              AutorouteSettings.readScope(scopeParameter.scanner, scopeParameter.layerStructure);
        } else if (nextToken == Keyword.CONTROL) {
          readOk = readControlScope(scopeParameter);
        } else if (nextToken == Keyword.FLIP_STYLE) {
          flipStyleRotateFirst = PlaceControl.readFlipStyleRotateFirst(scopeParameter.scanner);
        } else if (nextToken == Keyword.SNAP_ANGLE) {

          AngleRestriction snapAngle = readSnapAngle(scopeParameter.scanner);
          if (snapAngle != null) {
            scopeParameter.snapAngle = snapAngle;
          }
        } else {
          skipScope(scopeParameter.scanner);
        }
      }
      if (!readOk) {
        return false;
      }
    }

    // let's create a board based on the data we read (TODO: move this method
    // somewhere outside of the designforms.specctra package)
    boolean result = true;
    if (scopeParameter.boardHandling.getRoutingBoard() == null) {
      result = createBoard(scopeParameter, boardConstructionInfo);
    }
    RoutingBoard board = scopeParameter.boardHandling.getRoutingBoard();
    if (board == null) {
      return false;
    }
    if (flipStyleRotateFirst) {
      board.components.setFlipStyleRotateFirst(true);
    }
    if (scopeParameter.metadataOnly) {
      // Keepouts and planes carry no metadata; the metadata parser has no routing job to update.
      return result;
    }

    // insert the keepouts
    for (Shape.ReadAreaScopeResult currentArea : keepoutList) {
      if (!insertKeepout(
          currentArea, scopeParameter, KeepoutType.keepout, FixedState.SYSTEM_FIXED)) {
        return false;
      }
    }

    for (Shape.ReadAreaScopeResult currentArea : viaKeepoutList) {
      if (!insertKeepout(
          currentArea, scopeParameter, KeepoutType.via_keepout, FixedState.SYSTEM_FIXED)) {
        return false;
      }
    }

    for (Shape.ReadAreaScopeResult currentArea : wireKeepoutList) {
      if (!insertKeepout(
          currentArea, scopeParameter, KeepoutType.wire_keepout, FixedState.SYSTEM_FIXED)) {
        return false;
      }
    }

    for (Shape.ReadAreaScopeResult currentArea : placeKeepoutList) {
      if (!insertKeepout(
          currentArea, scopeParameter, KeepoutType.place_keepout, FixedState.SYSTEM_FIXED)) {
        return false;
      }
    }

    // insert the planes.
    for (ReadScopeParameter.PlaneInfo planeInfo : scopeParameter.planeList) {
      Net.Id netId = new Net.Id(planeInfo.netName, 1);
      if (!scopeParameter.netlist.contains(netId)) {
        Net newNet = scopeParameter.netlist.addNet(netId);
        if (newNet != null) {
          board.rules.nets.add(newNet.id.name, newNet.id.subnetNumber, true);
        }
      }
      final app.freerouting.rules.Net currentNet = board.rules.nets.get(planeInfo.netName, 1);
      if (currentNet == null) {
        FRLogger.warn(
            "Plane.read_scope: net not found at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        continue;
      }
      Area planeArea =
          Shape.transformAreaToBoard(planeInfo.area.shapeList, scopeParameter.coordinateTransform);
      final Layer currentLayer = (planeInfo.area.shapeList.iterator().next()).layer;
      if (currentLayer.no >= 0) {
        int clearanceClassIndex;
        if (planeInfo.area.clearanceClassName != null) {
          clearanceClassIndex =
              board.rules.clearanceMatrix.getNo(planeInfo.area.clearanceClassName);
          if (clearanceClassIndex < 0) {
            FRLogger.warn(
                "Structure.read_scope: clearance class not found at '"
                    + scopeParameter.scanner.getScopeIdentifier()
                    + "'");
            clearanceClassIndex = BoardRules.clearanceClassNone();
          }
        } else {
          clearanceClassIndex =
              currentNet
                  .getNetClass()
                  .defaultItemClearanceClasses
                  .get(DefaultItemClearanceClasses.ItemClass.AREA);
        }
        int[] netNumbers = new int[1];
        netNumbers[0] = currentNet.netNumber;
        ConductionArea insertedPlane =
            board.insertConductionArea(
                planeArea,
                currentLayer.no,
                netNumbers,
                clearanceClassIndex,
                false,
                FixedState.SYSTEM_FIXED);
        if (insertedPlane != null && planeInfo.area.clearanceClassName == null) {
          scopeParameter.planesWithInheritedClearance.add(insertedPlane);
        }
      } else {
        FRLogger.warn(
            "Plane.read_scope: unexpected layer name at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
    }
    insertMissingPowerPlanes(
        boardConstructionInfo.layerInfo,
        scopeParameter.netlist,
        board,
        scopeParameter.polygonWireNetsByLayer.keySet());

    // Apply DSN autoroute settings to the current routing job if they were parsed
    if (scopeParameter.autorouteSettings != null) {
      // Get the current routing job from the board manager
      RoutingJob currentJob = scopeParameter.boardHandling.getCurrentRoutingJob();
      if (currentJob != null && currentJob.routerSettings != null) {
        // Apply the DSN file's autoroute settings to the routing job
        currentJob.routerSettings.applyNewValuesFrom(scopeParameter.autorouteSettings);
        FRLogger.info("Applied DSN autoroute settings to routing job");
      }
    }

    return result;
  }

  /**
   * Turns {@code (type power)} layers into signal layers when the DSN file does not define any
   * plane for them.
   *
   * <p>A power layer is not routable. That is only meaningful when the layer really carries a
   * plane, either a {@code (plane ...)} scope or a {@code (use_net ...)} declaration on the layer.
   * Some exporters (e.g. KiCad) mark inner or even outer layers as {@code power} without exporting
   * the matching zone. Keeping such a layer non-routable would silently remove it from the router,
   * so it is promoted to a regular signal layer instead.
   */
  private static void promotePowerLayersWithoutPlane(
      ReadScopeParameter scopeParameter, BoardConstructionInfo boardConstructionInfo) {
    Set<Integer> layersWithPlane = new HashSet<>();
    for (ReadScopeParameter.PlaneInfo planeInfo : scopeParameter.planeList) {
      for (Shape planeShape : planeInfo.area.shapeList) {
        layersWithPlane.add(planeShape.layer.no);
      }
    }
    List<Layer> updatedLayers = new ArrayList<>(boardConstructionInfo.layerInfo.size());
    boolean changed = false;
    for (Layer currentLayer : boardConstructionInfo.layerInfo) {
      if (currentLayer.isSignal
          || !currentLayer.netNames.isEmpty()
          || layersWithPlane.contains(currentLayer.no)) {
        updatedLayers.add(currentLayer);
        continue;
      }
      Set<String> wireNets = scopeParameter.polygonWireNetsByLayer.get(currentLayer.name);
      if (wireNets != null && !wireNets.isEmpty()) {
        // The plane copper comes later, as (wire (polygon ...)) in the wiring scope: the layer
        // stays a plane layer, and its nets are plane nets, as with a (plane ...) scope.
        FRLogger.info(
            "Layer '"
                + currentLayer.name
                + "' is declared as a power layer and its copper is given as wire polygon(s) of"
                + " net(s) "
                + wireNets
                + " in the wiring. It stays a plane layer.");
        updatedLayers.add(
            new Layer(currentLayer.name, currentLayer.no, false, wireNets, currentLayer.zMm));
        changed = true;
      } else {
        String message =
            "Layer '"
                + currentLayer.name
                + "' is declared as a power layer but no plane is defined for it. It will be"
                + " treated as a signal layer.";
        if (scopeParameter.wiringIsRead) {
          FRLogger.warn(message);
        } else {
          FRLogger.debug(message);
        }
        updatedLayers.add(
            new Layer(
                currentLayer.name, currentLayer.no, true, currentLayer.netNames, currentLayer.zMm));
        changed = true;
      }
    }
    if (changed) {
      boardConstructionInfo.layerInfo.clear();
      boardConstructionInfo.layerInfo.addAll(updatedLayers);
    }
  }

  private boolean createBoard(
      ReadScopeParameter scopeParameter, BoardConstructionInfo boardConstructionInfo) {
    int layerCount = boardConstructionInfo.layerInfo.size();
    if (layerCount == 0) {
      FRLogger.warn(
          "Structure.create_board: layers missing in structure scope at '"
              + scopeParameter.scanner.getScopeIdentifier()
              + "'");
      return false;
    }
    promotePowerLayersWithoutPlane(scopeParameter, boardConstructionInfo);
    if (boardConstructionInfo.boundingShape == null) {
      // happens if the boundary shape with layer pcb is missing
      if (boardConstructionInfo.outlineShapes.isEmpty()) {
        FRLogger.warn(
            "Structure.create_board: outline missing at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        scopeParameter.boardOutlineOk = false;
        return false;
      }
      Iterator<Shape> it = boardConstructionInfo.outlineShapes.iterator();

      Rectangle boundingBox = it.next().boundingBox();
      while (it.hasNext()) {
        boundingBox = boundingBox.union(it.next().boundingBox());
      }
      boardConstructionInfo.boundingShape = boundingBox;
    }
    Rectangle boundingBox = boardConstructionInfo.boundingShape.boundingBox();
    app.freerouting.board.model.structure.Layer[] boardLayerArr =
        new app.freerouting.board.model.structure.Layer[layerCount];
    Iterator<Layer> it = boardConstructionInfo.layerInfo.iterator();
    for (int i = 0; i < layerCount; i++) {
      final Layer currentLayer = it.next();
      if (currentLayer.no < 0 || currentLayer.no >= layerCount) {
        FRLogger.warn(
            "Structure.create_board: illegal layer number at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      boardLayerArr[i] =
          new app.freerouting.board.model.structure.Layer(
              currentLayer.name, currentLayer.isSignal, currentLayer.zMm);
    }
    final app.freerouting.board.model.structure.LayerStructure boardLayerStructure =
        new app.freerouting.board.model.structure.LayerStructure(boardLayerArr);
    scopeParameter.layerStructure = new LayerStructure(boardConstructionInfo.layerInfo);

    // Calculate an approximate scaling between dsn coordinates and board
    // coordinates.
    // Keep fractional scales: integer division can otherwise collapse the board to zero.
    double scaleFactor = Math.max(scopeParameter.resolution, 1);

    double maxCoor = 0;
    for (int i = 0; i < 4; i++) {
      maxCoor = Math.max(maxCoor, Math.abs(boundingBox.coor[i] * scaleFactor));
    }
    if (maxCoor == 0) {
      scopeParameter.boardOutlineOk = false;
      return false;
    }
    // make scalefactor smaller, if there is a danger of integer overflow.
    while (5 * maxCoor >= Limits.CRIT_INT) {
      scaleFactor /= 10.0;
      maxCoor /= 10.0;
    }

    scopeParameter.coordinateTransform = new CoordinateTransform(scaleFactor, 0, 0);

    IntBox bounds = (IntBox) boundingBox.transformToBoard(scopeParameter.coordinateTransform);
    bounds = bounds.offset(1000);

    Collection<PolylineShape> boardOutlineShapes = new LinkedList<>();
    for (Shape currentShape : boardConstructionInfo.outlineShapes) {
      if (currentShape instanceof PolygonPath currentPath) {
        if (currentPath.width != 0) {
          // set the width to 0, because the offset function used in transform_to_board is
          // not
          // implemented
          // for shapes, which are not convex.
          currentShape = new PolygonPath(currentPath.layer, 0, currentPath.coordinateArr);
        }
      }
      PolylineShape currentBoardShape =
          (PolylineShape) currentShape.transformToBoard(scopeParameter.coordinateTransform);
      if (currentBoardShape.dimension() > 0) {
        boardOutlineShapes.add(currentBoardShape);
      }
    }
    if (boardOutlineShapes.isEmpty()) {
      // construct an outline from the boundingShape, if the outline is missing.
      PolylineShape currentBoardShape =
          (PolylineShape)
              boardConstructionInfo.boundingShape.transformToBoard(
                  scopeParameter.coordinateTransform);
      boardOutlineShapes.add(currentBoardShape);
    }
    final Collection<PolylineShape> holeShapes = separateHoles(boardOutlineShapes);
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(boardLayerStructure, 0);
    BoardRules boardRules = new BoardRules(boardLayerStructure, clearanceMatrix);
    Communication.SpecctraParserInfo specctraParserInfo =
        new Communication.SpecctraParserInfo(
            scopeParameter.stringQuote,
            scopeParameter.hostCad,
            scopeParameter.hostVersion,
            scopeParameter.constants,
            scopeParameter.writeResolution,
            scopeParameter.dsnFileGeneratedByHost);
    Communication boardCommunication =
        new Communication(
            scopeParameter.unit,
            scopeParameter.resolution,
            specctraParserInfo,
            scopeParameter.coordinateTransform,
            scopeParameter.idGenerator,
            scopeParameter.observers);

    if (boardCommunication.hostIsOldKicad()) {
      FRLogger.warn(
          "Structure.create_board: The DSN file was exported from an old KiCad version "
              + "that has known compatibility issues. Please update KiCad to version 6 or newer.");
    }

    PolylineShape[] outlineShapes = new PolylineShape[boardOutlineShapes.size()];
    Iterator<PolylineShape> it2 = boardOutlineShapes.iterator();
    for (int i = 0; i < outlineShapes.length; i++) {
      outlineShapes[i] = it2.next();
    }
    updateBoardRules(scopeParameter, boardConstructionInfo, boardRules);
    boardRules.setTraceAngleRestriction(scopeParameter.snapAngle);
    scopeParameter.boardHandling.createBoard(
        bounds,
        boardLayerStructure,
        outlineShapes,
        boardConstructionInfo.outlineClearanceClassName,
        boardRules,
        boardCommunication);

    BasicBoard board = scopeParameter.boardHandling.getRoutingBoard();

    // Insert the holes in the board outline as keepouts.
    for (PolylineShape currentOutlineHole : holeShapes) {
      for (int i = 0; i < boardLayerStructure.layers.length; i++) {
        board.insertObstacle(currentOutlineHole, i, 0, FixedState.SYSTEM_FIXED);
      }
    }

    return true;
  }

  enum KeepoutType {
    keepout,
    via_keepout,
    wire_keepout,
    place_keepout
  }

  private static class BoardConstructionInfo {

    Collection<Layer> layerInfo = new LinkedList<>();
    Shape boundingShape;
    List<Shape> outlineShapes = new LinkedList<>();
    String outlineClearanceClassName;
    int foundLayerCount;
    Collection<Rule> defaultRules = new LinkedList<>();
    Collection<LayerRule> layerDependentRules = new LinkedList<>();
  }

  private static class LayerRule {

    final String layerName;
    final Collection<Rule> rule;

    LayerRule(String layerName, Collection<Rule> rule) {
      this.layerName = layerName;
      this.rule = rule;
    }
  }

  /** Used to separate the holes in the outline. */
  private static class OutlineShape {

    final PolylineShape shape;
    final IntBox boundingBox;
    final TileShape[] convexShapes;
    boolean isHole;

    public OutlineShape(PolylineShape shape) {
      this.shape = shape;
      boundingBox = shape.boundingBox();
      convexShapes = shape.splitToConvex();
      isHole = false;
    }

    /** Returns true, if this shape contains all corners of otherShape. */
    private boolean containsAllCorners(OutlineShape otherShape) {
      if (this.convexShapes == null) {
        // calculation of the convex shapes failed
        return false;
      }
      int cornerCount = otherShape.shape.borderLineCount();
      for (int i = 0; i < cornerCount; i++) {
        Point currentCorner = otherShape.shape.corner(i);
        boolean isContained = false;
        for (int j = 0; j < this.convexShapes.length; j++) {
          if (this.convexShapes[j].contains(currentCorner)) {
            isContained = true;
            break;
          }
        }
        if (!isContained) {
          return false;
        }
      }
      return true;
    }
  }
}
