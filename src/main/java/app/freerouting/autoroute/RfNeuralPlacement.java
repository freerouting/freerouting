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
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.RfNeuralAcceptance;
import app.freerouting.rules.RfNeuralRfRules;
import app.freerouting.rules.RfSurrogateScorer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Optional RF neural placement. It runs before fanout. Unknown lock state moves nothing unless the
 * user names the components that may move, or allows every component.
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
    if (!RfNeuralScoring.ready(job)) {
      job.logInfo(
          "Neural placement is on, but router.rf.surrogate_model is not set. Nothing changed.");
      return;
    }
    if (job.kicadFootprintLocks == null && !unknownLocksMayMove(job)) {
      job.logInfo(
          "Neural placement moved nothing: the footprint lock state is unknown. Name the components"
              + " that may move with router.rf.placement_allow, or set"
              + " router.rf.placement_allow_all=true.");
      return;
    }
    if (job.kicadFootprintLocks == null) {
      if (Boolean.TRUE.equals(job.routerSettings.rf.placementAllowAll)) {
        job.logInfo(
            "Neural placement: the footprint lock state is unknown. Every otherwise movable"
                + " component may move because router.rf.placement_allow_all is true.");
      } else {
        job.logInfo(
            "Neural placement: the footprint lock state is unknown. Only these named components may"
                + " move: "
                + String.join(", ", allowedWhenUnknown(job))
                + ".");
      }
    }
    if (Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)) {
      job.logInfo(
          "Layout suggestion was requested, but no layout model is loaded. Placement continues"
              + " without that candidate. A layout suggestion is placement only and is never used"
              + " for traces or copper.");
    }
    List<RfSurrogateScorer.ScorableChain> chains = RfNeuralScoring.chains(job);
    int limit = candidateLimit(job);
    for (RfSurrogateScorer.ScorableChain chain : chains) {
      if (stopped(job)) {
        job.logInfo("Neural placement stopped between chains. Later chains were left unchanged.");
        return;
      }
      placeChain(job, chain, limit);
    }
  }

  private static void placeChain(RoutingJob job, RfSurrogateScorer.ScorableChain chain, int limit) {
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
    Map<String, Double> originalInputs = RfNeuralScoring.measured(job.board, job, chain);
    RfNeuralScoring.Result original =
        RfNeuralScoring.score(job.board, job, chain, Map.of(), originalInputs);
    Map<String, RfNeuralRfRules.ChainShape> originalShapes =
        RfNeuralRfRules.measureAll(job.board, RfNeuralScoring.chains(job));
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
    double originalScore = original.score();
    double bestScore = originalScore;
    double threshold = original.knownError();
    Snapshot accepted = Snapshot.capture(job);
    int tried = 0;
    int kept = 0;
    double bestCombined = 0.0;
    List<PlacementTrial> trials = roundRobin(job, movable);
    RoutingBoard keptBoard = job.board;
    for (PlacementTrial trialSpec : trials) {
      if (tried >= limit) {
        break;
      }
      if (stopped(job)) {
        job.board = keptBoard;
        job.logInfo(
            "Neural placement reached the time limit or a cancel between candidates. The last"
                + " accepted placement was kept.");
        return;
      }
      tried++;
      Candidate candidate = trialSpec.candidate();
      Component component = trialSpec.component();
      double moveMm = candidate.moveMm();
      // A rejected candidate is discarded. The next candidate starts from the last kept board so
      // an earlier accepted move is not lost. Undo cannot restore a move and a reroute.
      RoutingBoard trial = keptBoard.deepCopy();
      if (trial == null) {
        job.logInfo("Neural placement skipped a candidate because the board could not be copied.");
        continue;
      }
      job.board = trial;
      Component trialComponent = job.board.components.get(component.id);
      boolean applied =
          trialComponent != null && apply(job, chain.netNumbers(), trialComponent, candidate);
      if (!applied || trialComponent == null || !legal(job, trialComponent)) {
        job.board = keptBoard;
        job.logInfo(
            "Neural placement rejected "
                + candidate.describe()
                + " of "
                + component.name
                + " on chain "
                + chain.netNames()
                + ": not legal, change "
                + moveMm
                + " mm.");
        continue;
      }
      Map<String, double[]> moves = movesFrom(start, positions(job.board));
      reroute(job, chain.netNumbers());
      RfNeuralScoring.Result scored =
          RfNeuralScoring.score(job.board, job, chain, moves, originalInputs);
      Snapshot after = Snapshot.capture(job);
      String reason =
          rejectReason(
              job,
              originalInputs,
              scored,
              accepted,
              after,
              originalScore,
              bestScore,
              threshold,
              chain,
              originalShapes);
      double changeMm =
          scored.layout() == null
              ? moveMm
              : Math.max(moveMm, RfNeuralAcceptance.changeMm(scored.layout(), originalInputs));
      if (reason == null) {
        RfNeuralAcceptance.BidirectionalGain gains =
            RfNeuralScoring.bidirectional(job, chain, scored.layout(), originalInputs);
        bestCombined = gains.combined();
        bestScore = scored.score();
        accepted = after;
        keptBoard = job.board;
        kept++;
        job.logInfo(
            "Neural placement kept "
                + candidate.describe()
                + " of "
                + trialComponent.name
                + " with predicted score "
                + scored.score()
                + ", forward "
                + gains.forward()
                + ", backward "
                + gains.backward()
                + ", lowest combined "
                + gains.combined()
                + ", threshold "
                + threshold
                + ", change "
                + changeMm
                + " mm.");
      } else {
        job.board = keptBoard;
        job.logInfo(
            "Neural placement rejected "
                + candidate.describe()
                + " of "
                + component.name
                + " on chain "
                + chain.netNames()
                + ": "
                + reason
                + ", change "
                + changeMm
                + " mm.");
      }
    }
    job.logInfo(
        "Neural placement tried "
            + tried
            + " candidate(s) and kept "
            + kept
            + " for chain "
            + chain.netNames()
            + ". Lowest accepted combined gain "
            + bestCombined
            + ", threshold "
            + threshold
            + ".");
    job.board = keptBoard;
  }

  private static String rejectReason(
      RoutingJob job,
      Map<String, Double> originalInputs,
      RfNeuralScoring.Result scored,
      Snapshot accepted,
      Snapshot after,
      double originalScore,
      double bestScore,
      double threshold,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, RfNeuralRfRules.ChainShape> originalShapes) {
    if (scored.refusal() != null || scored.score() == null || scored.layout() == null) {
      return "unrouted";
    }
    if (RfNeuralAcceptance.nearlyIdentical(
        scored.layout(), originalInputs, RfNeuralScoring.identicalMm(job))) {
      return "identical";
    }
    if (after.unrouted > accepted.unrouted) {
      return "unrouted";
    }
    if (after.violations > accepted.violations) {
      return "not legal";
    }
    String rfReason = RfNeuralScoring.rfReject(job, chain, originalShapes);
    if (rfReason != null) {
      return rfReason;
    }
    RfNeuralAcceptance.BidirectionalGain gains =
        RfNeuralScoring.bidirectional(job, chain, scored.layout(), originalInputs);
    if (!gains.accepted(threshold)
        || scored.score() <= bestScore
        || scored.score() <= originalScore) {
      return "no better score (forward "
          + gains.forward()
          + ", backward "
          + gains.backward()
          + ", lowest combined "
          + gains.combined()
          + ", threshold "
          + threshold
          + ")";
    }
    return null;
  }

  private static List<PlacementTrial> roundRobin(RoutingJob job, List<Component> movable) {
    List<List<Candidate>> perComponent = new ArrayList<>();
    int longest = 0;
    for (Component component : movable) {
      List<Candidate> list = candidates(job, component);
      perComponent.add(list);
      longest = Math.max(longest, list.size());
    }
    List<PlacementTrial> trials = new ArrayList<>();
    for (int index = 0; index < longest; index++) {
      for (int componentIndex = 0; componentIndex < movable.size(); componentIndex++) {
        List<Candidate> list = perComponent.get(componentIndex);
        if (index < list.size()) {
          trials.add(new PlacementTrial(movable.get(componentIndex), list.get(index)));
        }
      }
    }
    return trials;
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
      if (!mayMoveByLock(job, component)) {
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
    // Rotations and a 1 mm move come first so a chain with several unlocked parts still
    // tries them inside the candidate limit.
    result.add(new Candidate(0.0, 0.0, 1));
    result.add(new Candidate(0.0, 0.0, 3));
    if (maxMove >= 1.0) {
      result.add(new Candidate(-1.0, 0.0, 0));
      result.add(new Candidate(1.0, 0.0, 0));
      result.add(new Candidate(0.0, -1.0, 0));
      result.add(new Candidate(0.0, 1.0, 0));
    }
    int[] signs = {-1, 1};
    for (int step = 1; step <= steps; step++) {
      double distance = step * GRID_MM;
      if (distance == 1.0) {
        continue;
      }
      for (int sign : signs) {
        result.add(new Candidate(sign * distance, 0.0, 0));
        result.add(new Candidate(0.0, sign * distance, 0));
      }
    }
    result.add(new Candidate(GRID_MM, 0.0, 1));
    result.add(new Candidate(-GRID_MM, 0.0, 1));
    result.add(new Candidate(0.0, GRID_MM, 3));
    result.add(new Candidate(0.0, -GRID_MM, 3));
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
        job.board.searchTreeManager.remove(item);
        item.turn90Degree(candidate.quarterTurns, pole);
        job.board.searchTreeManager.insert(item);
      }
    }
    if (candidate.dxMm != 0.0 || candidate.dyMm != 0.0) {
      int dx = boardUnits(job.board, candidate.dxMm);
      int dy = boardUnits(job.board, candidate.dyMm);
      IntVector vector = new IntVector(dx, dy);
      job.board.components.move(component.id, vector);
      for (Item item : job.board.getComponentItems(component.id)) {
        item.moveBy(vector);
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

  private static boolean unknownLocksMayMove(RoutingJob job) {
    if (Boolean.TRUE.equals(job.routerSettings.rf.placementAllowAll)) {
      return true;
    }
    return !allowedWhenUnknown(job).isEmpty();
  }

  private static boolean mayMoveByLock(RoutingJob job, Component component) {
    if (job.kicadFootprintLocks != null) {
      Boolean locked = job.kicadFootprintLocks.locked(component.name);
      return locked != null && !locked;
    }
    if (Boolean.TRUE.equals(job.routerSettings.rf.placementAllowAll)) {
      return true;
    }
    return allowedWhenUnknown(job).contains(component.name);
  }

  private static Set<String> allowedWhenUnknown(RoutingJob job) {
    Set<String> names = new TreeSet<>();
    if (job.routerSettings.rf.placementAllow != null) {
      for (String name : job.routerSettings.rf.placementAllow) {
        if (name != null) {
          names.add(name);
        }
      }
    }
    return names;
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

  private record PlacementTrial(Component component, Candidate candidate) {}

  private record Candidate(double dxMm, double dyMm, int quarterTurns) {
    String describe() {
      if (quarterTurns != 0 && dxMm == 0.0 && dyMm == 0.0) {
        return "rotation " + (quarterTurns * 90);
      }
      if (quarterTurns != 0) {
        return "rotation " + (quarterTurns * 90) + " and move " + dxMm + " mm, " + dyMm + " mm";
      }
      return "move " + dxMm + " mm, " + dyMm + " mm";
    }

    double moveMm() {
      return Math.hypot(dxMm, dyMm);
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
