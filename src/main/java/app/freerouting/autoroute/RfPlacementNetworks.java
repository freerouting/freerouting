package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.core.RfGraphPlacementModelLoader;
import app.freerouting.core.RoutingJob;
import app.freerouting.rules.RfGraphPlacementModel;
import app.freerouting.rules.RfLayoutModel;
import app.freerouting.rules.RfSurrogateModel;
import app.freerouting.rules.RfSurrogateScorer;
import app.freerouting.settings.RfSettings;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** The networks switched on for layout placement. A network that cannot be used is an error. */
final class RfPlacementNetworks {

  /** A switched-on network cannot be loaded or used. */
  static final class NetworkException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    NetworkException(String network, String setting, String reason, Throwable cause) {
      super(
          "Layout placement stopped: the "
              + network
              + " network is switched on but cannot be used ("
              + reason
              + "). Check "
              + setting
              + " or switch the network off.",
          cause);
    }
  }

  /** Source of suggested poses. A suggestion is {centre x, centre y, rotation index}. */
  interface Source {
    String name();

    /** Suggestions for a whole starting layout, indexed by part. */
    double[][] layout();

    /** Recomputes suggestions from the current layout. */
    void refresh(List<Part> movable, Random random);

    double[] suggestion(Part part);
  }

  final List<Source> sources = new ArrayList<>();
  RfLayoutModel layoutModel;
  RfGraphPlacementModel graphModel;
  RfSurrogateModel rfModel;
  List<RfSurrogateScorer.ScorableChain> rfChains = List.of();
  boolean rfScoring;

  static boolean isSet(String value) {
    return value != null && !value.isBlank();
  }

  /** Loads every switched-on network before any part moves. */
  static RfPlacementNetworks load(RoutingJob job) {
    RfPlacementNetworks result = new RfPlacementNetworks();
    RfSettings rf = job.routerSettings.rf;
    if (isSet(rf.layoutModel)) {
      try {
        result.layoutModel = job.loadLayoutModel();
        if (result.layoutModel == null) {
          throw new IllegalArgumentException("no model");
        }
      } catch (RuntimeException e) {
        throw new NetworkException("v22_layout", "router.rf.layout_model", e.getMessage(), e);
      }
    }
    if (Boolean.FALSE.equals(rf.layoutCircuitFollow)) {
      String reason = "it needs circuit-following placement, router.rf.layout_circuit_follow";
      if (isSet(rf.layoutGraphModel)) {
        throw new NetworkException("v26_2/B", "router.rf.layout_graph_model", reason, null);
      }
      if (Boolean.TRUE.equals(rf.layoutRfScoring)) {
        throw new NetworkException("v23_measured", "router.rf.layout_rf_scoring", reason, null);
      }
    }
    if (isSet(rf.layoutGraphModel)) {
      try {
        result.graphModel = RfGraphPlacementModelLoader.load(Path.of(rf.layoutGraphModel.trim()));
      } catch (RuntimeException e) {
        throw new NetworkException("v26_2/B", "router.rf.layout_graph_model", e.getMessage(), e);
      }
      job.logInfo(
          "Loaded graph placement network with "
              + result.graphModel.memberCount()
              + " member(s) from "
              + rf.layoutGraphModel
              + ". Its suggestions are kept only when the score improves.");
    }
    if (Boolean.TRUE.equals(rf.layoutRfScoring)) {
      result.loadRf(job);
    }
    return result;
  }

  private void loadRf(RoutingJob job) {
    String setting = "router.rf.surrogate_model";
    if (!isSet(job.routerSettings.rf.surrogateModel)) {
      throw new NetworkException("v23_measured", setting, "no model file is set", null);
    }
    try {
      rfModel = job.loadSurrogateModel();
      if (!job.usesShortestChainScorer() && (rfModel == null || !rfModel.usesMeasuredInputs())) {
        throw new IllegalArgumentException(
            "the model does not use measured inputs, which the both-ways check needs");
      }
      rfChains = RfSurrogateScorer.placementChains(job.board, rfModel);
    } catch (RuntimeException e) {
      throw new NetworkException("v23_measured", setting, e.getMessage(), e);
    }
    if (rfChains.isEmpty()) {
      throw new NetworkException(
          "v23_measured",
          setting,
          "this board has no RF chain the network can score; an RF net class must name a"
              + " supported frequency, such as RF_435MHz",
          null);
    }
    rfScoring = true;
    job.logInfo("RF scoring in layout placement: " + rfChains.size() + " RF chain(s).");
  }

  void attach(RfPlacementModel model, RfPlacementStats stats) {
    if (layoutModel != null) {
      stats.networkCalls.put(RfPlacementStats.LAYOUT_NET, 0L);
      sources.add(new LayoutSource(model, stats));
    }
    if (graphModel != null) {
      stats.networkCalls.put(RfPlacementStats.GRAPH_NET, 0L);
      sources.add(new GraphSource(model, stats));
    }
    if (rfScoring) {
      stats.networkCalls.put(RfPlacementStats.RF_NET, 0L);
    }
  }

  private static double[] bounds(RfPlacementModel model) {
    double[] b = model.bounds;
    return new double[] {b[0], -b[3], b[2], -b[1]};
  }

  /** Converts a KiCad origin and angle to a centre and rotation index. */
  private static double[] pose(RfPlacementModel model, Part part, double x, double y, double deg) {
    int rot = model.rotationIndex(deg);
    double[] local = part.boxes[rot];
    return new double[] {x + (local[0] + local[2]) / 2.0, -y + (local[1] + local[3]) / 2.0, rot};
  }

  private final class LayoutSource implements Source {
    private final double[][] poses;

    LayoutSource(RfPlacementModel model, RfPlacementStats stats) {
      double[] b = bounds(model);
      poses = new double[model.parts.size()][];
      for (Part part : model.parts) {
        if (!part.movable || part.can) {
          continue;
        }
        double[] features =
            RfLayoutModel.features(
                part.modelKind,
                true,
                !part.front,
                part.index,
                model.parts.size(),
                b[2] - b[0],
                b[3] - b[1],
                model.job.routerSettings.rf.layoutBand);
        RfLayoutModel.Pose p = layoutModel.predict(features, b[0], b[1], b[2], b[3]);
        stats.called(name());
        poses[part.index] = pose(model, part, p.xmm(), p.ymm(), p.rotationDegrees());
      }
    }

    @Override
    public String name() {
      return RfPlacementStats.LAYOUT_NET;
    }

    @Override
    public double[][] layout() {
      return poses;
    }

    @Override
    public void refresh(List<Part> movable, Random random) {
      // The inputs of this network do not depend on the current layout.
    }

    @Override
    public double[] suggestion(Part part) {
      return poses[part.index];
    }
  }

  private final class GraphSource implements Source {
    private final RfPlacementModel model;
    private final RfPlacementStats stats;
    private final List<Part> parts = new ArrayList<>();
    private final int[] node;
    private final List<RfGraphPlacementModel.Edge> edges = new ArrayList<>();
    private final double[][] poses;

    GraphSource(RfPlacementModel model, RfPlacementStats stats) {
      this.model = model;
      this.stats = stats;
      node = new int[model.parts.size()];
      poses = new double[model.parts.size()][];
      java.util.Arrays.fill(node, -1);
      for (Part part : model.parts) {
        if (!part.can && (part.movable || part.active)) {
          node[part.index] = parts.size();
          parts.add(part);
        }
      }
      for (NetLink link : model.nets) {
        double weight = RfGraphPlacementModel.edgeWeight(link.supply, link.pads.size());
        for (int i = 0; i < link.parts.size(); i++) {
          for (int j = i + 1; j < link.parts.size(); j++) {
            int a = node[link.parts.get(i).index];
            int b = node[link.parts.get(j).index];
            if (a >= 0 && b >= 0) {
              edges.add(new RfGraphPlacementModel.Edge(a, b, weight));
            }
          }
        }
      }
    }

    @Override
    public String name() {
      return RfPlacementStats.GRAPH_NET;
    }

    private double[][] run(boolean[] hidden, boolean refine) {
      List<RfGraphPlacementModel.Node> nodes = new ArrayList<>();
      for (Part part : parts) {
        double[] box = part.movable ? part.boxes[0] : part.box;
        boolean rf = part.nets.stream().anyMatch(link -> link.rf);
        nodes.add(
            new RfGraphPlacementModel.Node(
                part.modelKind,
                box[2] - box[0],
                box[3] - box[1],
                !part.front,
                !part.movable,
                rf,
                part.pads.size() + part.holes.size(),
                part.posX,
                -part.posY,
                part.movable ? model.rotations[part.rot] : part.startRot));
      }
      RfGraphPlacementModel.Pose[] out =
          graphModel.predict(nodes, edges, hidden, bounds(model), refine);
      stats.called(name());
      double[][] result = new double[model.parts.size()][];
      for (int i = 0; i < out.length; i++) {
        if (out[i] != null) {
          Part part = parts.get(i);
          result[part.index] = pose(model, part, out[i].x(), out[i].y(), out[i].rotation());
        }
      }
      return result;
    }

    @Override
    public double[][] layout() {
      boolean[] hidden = new boolean[parts.size()];
      for (int i = 0; i < hidden.length; i++) {
        hidden[i] = parts.get(i).movable;
      }
      return run(hidden, true);
    }

    @Override
    public void refresh(List<Part> movable, Random random) {
      // Hide 30 percent of the parts, the lower end of the range used in training.
      boolean[] hidden = new boolean[parts.size()];
      boolean any = false;
      for (Part part : movable) {
        if (random.nextDouble() < 0.3) {
          hidden[node[part.index]] = true;
          any = true;
        }
      }
      if (!any && !movable.isEmpty()) {
        hidden[node[movable.get(random.nextInt(movable.size())).index]] = true;
      }
      double[][] fresh = run(hidden, false);
      for (int i = 0; i < fresh.length; i++) {
        if (fresh[i] != null) {
          poses[i] = fresh[i];
        }
      }
    }

    @Override
    public double[] suggestion(Part part) {
      return poses[part.index];
    }
  }
}
