package app.freerouting.board.physics;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.Stoppable;
import app.freerouting.settings.PhysicsSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Standalone, composable Vaelo PCB physics engine orchestrating Tier 1 {@link
 * StaticFieldContributor}s, {@link PhysicsRule} energy evaluation via {@link PhysicsEvaluator}, and
 * Tier 2 {@link GeometryTransformOperator}s on a thread-confined {@link RoutingBoard}.
 *
 * <p>Designed to be upgraded independently of any specific router or optimizer stage: new field
 * contributors, physical energy rules, and geometry operators can be registered via {@link
 * #builder()} without modifying core routing or optimization pipelines.
 */
public final class PhysicsEngine {

  private static final int DEFAULT_BLUR_PASSES = 4;

  /** Default Tier 1 contributor rasterizing static copper (vias, pins, planes, outline). */
  public static final StaticFieldContributor DEFAULT_STATIC_FIELD_CONTRIBUTOR =
      new StaticFieldContributor() {
        @Override
        public String id() {
          return "static_board_copper";
        }

        @Override
        public void contribute(BasicBoard board, BoardFieldContext context) {
          context.rasterizeStaticBoard(board, DEFAULT_BLUR_PASSES);
        }
      };

  private final List<StaticFieldContributor> fieldContributors;
  private final PhysicsEvaluator evaluator;
  private final List<GeometryTransformOperator> postOperators;
  private final double gridResolutionMm;
  private final int maxIterations;
  private final boolean relaxTraces;

  private PhysicsEngine(Builder builder) {
    this.fieldContributors = List.copyOf(builder.fieldContributors);
    this.evaluator = builder.evaluator;
    this.postOperators = List.copyOf(builder.postOperators);
    this.gridResolutionMm = builder.gridResolutionMm;
    this.maxIterations = builder.maxIterations;
    this.relaxTraces = builder.relaxTraces;
  }

  /** Creates a new {@link Builder} initialized with default Tier 1 field rasterization. */
  public static Builder builder() {
    return new Builder();
  }

  /** Builds the default physics engine configured from {@link PhysicsSettings}. */
  public static PhysicsEngine defaultEngine(PhysicsSettings settings) {
    double identityWeight =
        (settings != null && settings.identityWeight != null) ? settings.identityWeight : 1.0;
    double repulsionWeight =
        (settings != null && settings.repulsionWeight != null) ? settings.repulsionWeight : 1.0;
    PhysicsEvaluator evaluator =
        new PhysicsEvaluator(
            List.of(IdentityPhysicsRule.INSTANCE, ElectrostaticRepulsionRule.INSTANCE),
            new double[] {identityWeight, repulsionWeight});
    return builder()
        .fromSettings(settings)
        .evaluator(evaluator)
        .relaxTraces(repulsionWeight > 0.0)
        .build();
  }

  /**
   * Executes the configured Tier 1 field build, Tier 2 relaxation, and post-pass operators on
   * {@code board}.
   */
  public PhysicsOptimizationPass.Result run(RoutingBoard board, Stoppable stoppable) {
    long startNanos = System.nanoTime();
    if (board == null || this.evaluator == null) {
      return new PhysicsOptimizationPass.Result(0.0, 0.0, 0, 0, 0, System.nanoTime() - startNanos);
    }

    BoardFieldContext context = BoardFieldContext.fromBoard(board, this.gridResolutionMm);
    context.clearFields();
    for (int i = 0, n = this.fieldContributors.size(); i < n; i++) {
      this.fieldContributors.get(i).contribute(board, context);
    }

    PhysicsOptimizationPass.Result relaxResult =
        PhysicsOptimizationPass.runWithContext(
            board,
            context,
            this.evaluator,
            this.maxIterations,
            this.relaxTraces,
            stoppable,
            startNanos);

    if (this.postOperators.isEmpty() || isCancelled(stoppable)) {
      return relaxResult;
    }

    AngleRestriction angleRestriction =
        board.rules != null ? board.rules.getTraceAngleRestriction() : AngleRestriction.NONE;
    int extraTried = 0;
    int extraAccepted = 0;
    TreeSet<Integer> traceIds = new TreeSet<>();
    for (Trace trace : board.getTraces()) {
      if (trace instanceof PolylineTrace polylineTrace) {
        traceIds.add(polylineTrace.getId());
      }
    }

    for (int opIdx = 0, opCount = this.postOperators.size(); opIdx < opCount; opIdx++) {
      if (isCancelled(stoppable)) {
        break;
      }
      GeometryTransformOperator operator = this.postOperators.get(opIdx);
      for (int id : traceIds) {
        if (isCancelled(stoppable)) {
          break;
        }
        PolylineTrace target = findTraceById(board, id);
        if (target == null || target.isShoveFixed() || target.isUserFixed()) {
          continue;
        }
        double cutoffUnits =
            Math.max(6.0 * target.getHalfWidth(), 3.0 * context.getCellSizeBoardUnits());
        PhysicsOptimizationPass.MoveAttempt attempt =
            operator.proposeAndApply(
                board, context, this.evaluator, target, angleRestriction, cutoffUnits);
        extraTried += attempt.tried();
        if (attempt.accepted()) {
          extraAccepted++;
        }
      }
    }

    double finalEnergy =
        (extraAccepted > 0)
            ? this.evaluator.evaluateBoard(board, context)
            : relaxResult.finalEnergy();
    return new PhysicsOptimizationPass.Result(
        relaxResult.initialEnergy(),
        finalEnergy,
        relaxResult.iterations(),
        relaxResult.triedMoves() + extraTried,
        relaxResult.acceptedMoves() + extraAccepted,
        System.nanoTime() - startNanos);
  }

  private static PolylineTrace findTraceById(RoutingBoard board, int id) {
    for (Trace trace : board.getTraces()) {
      if (trace instanceof PolylineTrace polylineTrace && polylineTrace.getId() == id) {
        return polylineTrace;
      }
    }
    return null;
  }

  private static boolean isCancelled(Stoppable stoppable) {
    return (stoppable != null && stoppable.isStopRequested())
        || Thread.currentThread().isInterrupted();
  }

  /** Fluent builder for assembling custom or upgraded {@link PhysicsEngine} pipelines. */
  public static final class Builder {

    private final List<StaticFieldContributor> fieldContributors = new ArrayList<>(2);
    private final List<GeometryTransformOperator> postOperators = new ArrayList<>(2);
    private PhysicsEvaluator evaluator = PhysicsEvaluator.identity(1.0);
    private double gridResolutionMm = BoardFieldContext.DEFAULT_RESOLUTION_MM;
    private int maxIterations = PhysicsOptimizationPass.DEFAULT_MAX_ITERATIONS;
    private boolean relaxTraces = true;

    private Builder() {
      this.fieldContributors.add(DEFAULT_STATIC_FIELD_CONTRIBUTOR);
    }

    /** Applies grid resolution and iteration bounds from {@link PhysicsSettings}. */
    public Builder fromSettings(PhysicsSettings settings) {
      if (settings != null) {
        if (settings.gridResolutionMm != null
            && Double.isFinite(settings.gridResolutionMm)
            && settings.gridResolutionMm > 0.0) {
          this.gridResolutionMm = settings.gridResolutionMm;
        }
        if (settings.maxIterations != null && settings.maxIterations >= 0) {
          this.maxIterations = settings.maxIterations;
        }
      }
      return this;
    }

    /** Replaces the Tier 1 static field contributors. */
    public Builder fieldContributors(List<StaticFieldContributor> contributors) {
      this.fieldContributors.clear();
      if (contributors != null) {
        this.fieldContributors.addAll(contributors);
      }
      return this;
    }

    /** Appends a Tier 1 static field contributor. */
    public Builder addFieldContributor(StaticFieldContributor contributor) {
      if (contributor != null) {
        this.fieldContributors.add(contributor);
      }
      return this;
    }

    /** Sets the scalar energy evaluator. */
    public Builder evaluator(PhysicsEvaluator evaluator) {
      if (evaluator != null) {
        this.evaluator = evaluator;
      }
      return this;
    }

    /** Appends a post-relaxation {@link GeometryTransformOperator}. */
    public Builder addPostOperator(GeometryTransformOperator operator) {
      if (operator != null) {
        this.postOperators.add(operator);
      }
      return this;
    }

    /** Enables or disables Tier 2 trace relaxation and straightening. */
    public Builder relaxTraces(boolean relaxTraces) {
      this.relaxTraces = relaxTraces;
      return this;
    }

    /** Builds the configured {@link PhysicsEngine}. */
    public PhysicsEngine build() {
      return new PhysicsEngine(this);
    }
  }
}
