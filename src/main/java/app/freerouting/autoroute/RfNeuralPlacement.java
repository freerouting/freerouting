package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.IntVector;
import app.freerouting.geometry.planar.Point;
import app.freerouting.io.FileFormat;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.RfSurrogateModel;
import app.freerouting.rules.RfSurrogateScorer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Optional RF neural placement. It runs before fanout. Unknown lock state moves nothing. The plugin
 * path is refused because the plugin does not write component positions back.
 */
public final class RfNeuralPlacement {

  private static final double GRID_MM = 0.5;

  private RfNeuralPlacement() {}

  /** Runs neural placement when the setting is on. Does nothing when it is off. */
  public static void run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.neuralPlacement)) {
      return;
    }
    if (job.input != null && job.input.format == FileFormat.KICAD_DESIGN_JSON) {
      job.logInfo(
          "Neural placement refused: the KiCad plugin does not write component positions back.");
      return;
    }
    RfSurrogateModel model = job.loadSurrogateModel();
    if (model == null) {
      job.logInfo(
          "Neural placement is on, but router.rf.surrogate_model is not set. Nothing changed.");
      return;
    }
    if (job.kicadFootprintLocks == null) {
      job.logInfo(
          "Neural placement moved nothing: the footprint lock state is unknown, so every component"
              + " is treated as locked.");
      return;
    }
    if (Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)) {
      job.logInfo(
          "Layout suggestion was requested, but no layout model is loaded. Placement continues"
              + " without that candidate. A layout suggestion is placement only and is never used"
              + " for traces or copper.");
    }
    List<RfSurrogateScorer.ScorableChain> chains =
        RfSurrogateScorer.scorableChains(job.board, model);
    int limit = candidateLimit(job);
    for (RfSurrogateScorer.ScorableChain chain : chains) {
      if (stopped(job)) {
        job.logInfo("Neural placement stopped between chains. Later chains were left unchanged.");
        return;
      }
      placeChain(job, model, chain, limit);
    }
  }

  private static void placeChain(
      RoutingJob job, RfSurrogateModel model, RfSurrogateScorer.ScorableChain chain, int limit) {
    RoutingBoard saved = job.board;
    RoutingBoard probe = saved.deepCopy();
    if (probe == null) {
      job.logInfo(
          "Neural placement skipped chain "
              + chain.netNames()
              + ": the board could not be copied.");
      return;
    }
    job.board = probe;
    reroute(job, chain.netNumbers());
    Map<String, Double> originalInputs = RfSurrogateScorer.measuredInputs(job.board, model, chain);
    RfSurrogateScorer.ChainScore original = scoreOf(job.board, model, chain, originalInputs);
    job.board = saved;
    if (original.refusal() != null || original.score() == null) {
      job.logInfo(
          "Neural placement skipped chain " + chain.netNames() + ": " + original.refusal() + ".");
      return;
    }
    List<Component> movable = movableComponents(job, chain);
    if (movable.isEmpty()) {
      job.logInfo("Neural placement found no movable component on chain " + chain.netNames() + ".");
      return;
    }
    Map<String, double[]> start = positions(job.board);
    double best = original.score();
    Snapshot accepted = Snapshot.capture(job);
    int tried = 0;
    int kept = 0;
    for (Component component : movable) {
      for (Candidate candidate : candidates(job, component)) {
        if (tried >= limit) {
          break;
        }
        if (stopped(job)) {
          job.logInfo(
              "Neural placement reached the time limit or a cancel between candidates. The last"
                  + " accepted placement was kept.");
          return;
        }
        tried++;
        // Undo cannot restore a pristine board after a move and a reroute.
        RoutingBoard beforeCandidate = job.board;
        RoutingBoard trial = beforeCandidate.deepCopy();
        if (trial == null) {
          job.logInfo(
              "Neural placement skipped a candidate because the board could not be copied.");
          continue;
        }
        job.board = trial;
        Component trialComponent = job.board.components.get(component.id);
        boolean applied =
            trialComponent != null && apply(job, chain.netNumbers(), trialComponent, candidate);
        if (!applied || trialComponent == null || !legal(job, trialComponent)) {
          job.board = beforeCandidate;
          continue;
        }
        Map<String, double[]> moves = movesFrom(start, positions(job.board));
        reroute(job, chain.netNumbers());
        RfSurrogateScorer.ChainScore scored =
            scoreWithMoves(job.board, model, chain, moves, originalInputs);
        Snapshot after = Snapshot.capture(job);
        boolean improved =
            scored.refusal() == null
                && scored.score() != null
                && scored.score() > best + original.knownError()
                && after.unrouted <= accepted.unrouted
                && after.violations <= accepted.violations;
        if (improved) {
          best = scored.score();
          accepted = after;
          kept++;
          job.logInfo(
              "Neural placement kept "
                  + candidate.describe()
                  + " of "
                  + trialComponent.name
                  + " with predicted score "
                  + scored.score()
                  + ".");
        } else {
          job.board = beforeCandidate;
        }
      }
    }
    job.logInfo(
        "Neural placement tried "
            + tried
            + " candidate(s) and kept "
            + kept
            + " for chain "
            + chain.netNames()
            + ".");
  }

  private static List<Component> movableComponents(
      RoutingJob job, RfSurrogateScorer.ScorableChain chain) {
    Set<Integer> ids = new TreeSet<>();
    for (Pin pin : pinsOnChain(job.board, chain.netNumbers())) {
      ids.add(pin.getComponentId());
    }
    List<Component> movable = new ArrayList<>();
    Set<String> excluded = excluded(job);
    for (int id : ids) {
      Component component = job.board.components.get(id);
      if (component == null || !component.isPlaced()) {
        continue;
      }
      if (component.positionFixed || excluded.contains(component.name)) {
        continue;
      }
      Boolean locked = job.kicadFootprintLocks.locked(component.name);
      if (locked == null || locked) {
        continue;
      }
      if (isConnector(component)
          || isMountingHole(component)
          || nearBoardEdge(job.board, component)) {
        continue;
      }
      if (hasLockedCopper(job.board, component, chain.netNumbers())) {
        continue;
      }
      movable.add(component);
    }
    return movable;
  }

  private static List<Pin> pinsOnChain(RoutingBoard board, Set<Integer> nets) {
    List<Pin> pins = new ArrayList<>();
    for (Pin pin : board.getPins()) {
      for (int net : nets) {
        if (pin.containsNet(net)) {
          pins.add(pin);
          break;
        }
      }
    }
    return pins;
  }

  private static boolean hasLockedCopper(
      RoutingBoard board, Component component, Set<Integer> chainNets) {
    for (Pin pin : board.getComponentPins(component.id)) {
      for (Item contact : pin.getNormalContacts()) {
        if ((contact instanceof Trace || contact instanceof Via) && contact.isUserFixed()) {
          return true;
        }
        if (contact instanceof Trace trace) {
          boolean onChain = false;
          for (int net : chainNets) {
            if (trace.containsNet(net)) {
              onChain = true;
              break;
            }
          }
          if (!onChain) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private static List<Candidate> candidates(RoutingJob job, Component component) {
    double maxMove =
        job.routerSettings.rf.placementMaxMoveMm == null
            ? 2.0
            : job.routerSettings.rf.placementMaxMoveMm;
    List<Candidate> result = new ArrayList<>();
    int steps = (int) Math.floor(maxMove / GRID_MM);
    int[] signs = {-1, 1};
    for (int step = 1; step <= steps; step++) {
      for (int sign : signs) {
        result.add(new Candidate(sign * step * GRID_MM, 0.0, 0));
        result.add(new Candidate(0.0, sign * step * GRID_MM, 0));
      }
    }
    result.add(new Candidate(0.0, 0.0, 1));
    result.add(new Candidate(0.0, 0.0, 3));
    return result;
  }

  private static boolean apply(
      RoutingJob job, Set<Integer> nets, Component component, Candidate candidate) {
    unroute(job.board, nets);
    Point location = component.getLocation();
    if (location == null) {
      return false;
    }
    IntPoint pole = location.toFloat().round();
    if (candidate.quarterTurns != 0) {
      job.board.components.turn90Degree(component.id, candidate.quarterTurns, pole);
      for (Item item : job.board.getComponentItems(component.id)) {
        item.turn90Degree(candidate.quarterTurns, pole);
      }
    }
    if (candidate.dxMm != 0.0 || candidate.dyMm != 0.0) {
      int dx = boardUnits(job.board, candidate.dxMm);
      int dy = boardUnits(job.board, candidate.dyMm);
      IntVector vector = new IntVector(dx, dy);
      job.board.components.move(component.id, vector);
      for (Item item : job.board.getComponentItems(component.id)) {
        item.translateBy(vector);
      }
    }
    return true;
  }

  private static boolean legal(RoutingJob job, Component moved) {
    IntBox movedBox = componentBox(job.board, moved);
    IntBox boardBox = job.board.getBoundingBox();
    if (movedBox.ll.x < boardBox.ll.x
        || movedBox.ll.y < boardBox.ll.y
        || movedBox.ur.x > boardBox.ur.x
        || movedBox.ur.y > boardBox.ur.y) {
      return false;
    }
    if (job.kicadCourtyards == null) {
      job.logInfo(
          "Courtyard data is missing. Placement used the component outline, the pads and a"
              + " margin.");
    }
    for (Component other : job.board.components.getAll()) {
      if (other.id == moved.id || !other.isPlaced()) {
        continue;
      }
      if (movedBox.intersects(componentBox(job.board, other))) {
        return false;
      }
    }
    return true;
  }

  private static IntBox componentBox(RoutingBoard board, Component component) {
    IntBox box = IntBox.EMPTY;
    for (Item item : board.getComponentItems(component.id)) {
      box = box.union(item.boundingBox());
    }
    double margin = PhysicalLengthUnits.mmToBoard(0.2, board.communication);
    int pad = (int) Math.ceil(margin);
    return new IntBox(box.ll.x - pad, box.ll.y - pad, box.ur.x + pad, box.ur.y + pad);
  }

  private static void unroute(RoutingBoard board, Set<Integer> nets) {
    List<Item> remove = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      if (onChain(trace, nets) && !trace.isUserFixed()) {
        remove.add(trace);
      }
    }
    for (Via via : board.getVias()) {
      if (onChain(via, nets) && !via.isUserFixed()) {
        remove.add(via);
      }
    }
    for (Item item : remove) {
      board.removeItem(item);
    }
  }

  private static void reroute(RoutingJob job, Set<Integer> nets) {
    List<Pin> pins = pinsOnChain(job.board, nets);
    pins.sort((a, b) -> Integer.compare(a.getId(), b.getId()));
    int viaCosts = job.routerSettings.getViaCosts();
    for (Pin pin : pins) {
      if (pin.getUnconnectedSet(pin.getNetNumber(0)).isEmpty()) {
        continue;
      }
      job.board.autoroute(pin, job.routerSettings, viaCosts, job.thread, new TimeLimit(30_000));
    }
  }

  private static Map<String, double[]> positions(RoutingBoard board) {
    Map<String, double[]> result = new HashMap<>();
    for (Component component : board.components.getAll()) {
      FloatPoint location = component.getExactLocation();
      if (location == null) {
        continue;
      }
      result.put(
          component.name,
          new double[] {
            PhysicalLengthUnits.boardToMm(location.x, board.communication),
            PhysicalLengthUnits.boardToMm(location.y, board.communication)
          });
    }
    return result;
  }

  private static Map<String, double[]> movesFrom(
      Map<String, double[]> start, Map<String, double[]> now) {
    Map<String, double[]> moves = new HashMap<>();
    for (Map.Entry<String, double[]> entry : now.entrySet()) {
      double[] origin = start.get(entry.getKey());
      if (origin == null) {
        continue;
      }
      moves.put(
          entry.getKey(),
          new double[] {entry.getValue()[0] - origin[0], entry.getValue()[1] - origin[1]});
    }
    return moves;
  }

  private static RfSurrogateScorer.ChainScore scoreOf(
      RoutingBoard board,
      RfSurrogateModel model,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, Double> referenceInputs) {
    return scoreWithMoves(board, model, chain, Map.of(), referenceInputs);
  }

  private static RfSurrogateScorer.ChainScore scoreWithMoves(
      RoutingBoard board,
      RfSurrogateModel model,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, double[]> moves,
      Map<String, Double> referenceInputs) {
    return RfSurrogateScorer.scoreScorableChain(board, model, chain, moves, referenceInputs);
  }

  private static boolean onChain(Item item, Set<Integer> nets) {
    for (int net : nets) {
      if (item.containsNet(net)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isConnector(Component component) {
    String text = component.name == null ? "" : component.name.toUpperCase();
    return text.startsWith("J") || text.contains("CONN") || text.contains("SMA");
  }

  private static boolean isMountingHole(Component component) {
    String text = component.name == null ? "" : component.name.toUpperCase();
    return text.startsWith("H") || text.startsWith("MH");
  }

  private static boolean nearBoardEdge(RoutingBoard board, Component component) {
    IntBox box = componentBox(board, component);
    IntBox outline = board.getBoundingBox();
    int margin = (int) Math.ceil(PhysicalLengthUnits.mmToBoard(1.0, board.communication));
    return box.ll.x - outline.ll.x < margin
        || box.ll.y - outline.ll.y < margin
        || outline.ur.x - box.ur.x < margin
        || outline.ur.y - box.ur.y < margin;
  }

  private static Set<String> excluded(RoutingJob job) {
    Set<String> names = new TreeSet<>();
    if (job.routerSettings.rf.placementExclude != null) {
      for (String name : job.routerSettings.rf.placementExclude) {
        if (name != null) {
          names.add(name);
        }
      }
    }
    return names;
  }

  private static int boardUnits(RoutingBoard board, double millimetres) {
    double magnitude = PhysicalLengthUnits.mmToBoard(Math.abs(millimetres), board.communication);
    int units = (int) Math.round(magnitude);
    return millimetres < 0.0 ? -units : units;
  }

  private static int candidateLimit(RoutingJob job) {
    if (job.routerSettings.rf.neuralCandidates == null
        || job.routerSettings.rf.neuralCandidates < 1) {
      return 8;
    }
    return job.routerSettings.rf.neuralCandidates;
  }

  private static boolean stopped(RoutingJob job) {
    return job.thread != null && job.thread.isStopRequested();
  }

  private record Candidate(double dxMm, double dyMm, int quarterTurns) {
    String describe() {
      if (quarterTurns != 0) {
        return "rotation " + (quarterTurns * 90);
      }
      return "move " + dxMm + " mm, " + dyMm + " mm";
    }
  }

  private record Snapshot(int unrouted, int violations) {
    static Snapshot capture(RoutingJob job) {
      BoardStatistics stats = new BoardStatistics(job.board);
      int violations =
          new DesignRulesChecker(job.board, job.drcSettings).getAllClearanceViolations().size();
      int unrouted =
          stats.connections.incompleteCount == null ? 0 : stats.connections.incompleteCount;
      return new Snapshot(unrouted, violations);
    }
  }
}
