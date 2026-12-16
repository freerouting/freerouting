package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.tuning.DifferentialPairSkewTuner;
import app.freerouting.autoroute.tuning.MatchedGroupTuner;
import app.freerouting.autoroute.tuning.PostRouteLengthTuner;
import app.freerouting.core.RoutingJob;
import java.util.function.BooleanSupplier;

/**
 * Stage 5 ({@link app.freerouting.core.RoutingStage#LENGTH_TUNING}): satisfies physical or
 * electrical trace-length targets, intra-pair differential skew limits, and matched-group bus
 * timing before signal-integrity polish.
 *
 * <p>Runs single-ended length tuning ({@link PostRouteLengthTuner}) and matched-group tuning
 * ({@link MatchedGroupTuner}) followed by differential-pair skew equalization ({@link
 * DifferentialPairSkewTuner}) so any meander added to a pair member does not leave an uncorrected
 * skew violation.
 */
public final class LengthTuningStage {

  private LengthTuningStage() {}

  /**
   * Executes post-route length and skew tuning when enabled for the job.
   *
   * @param job the active routing job
   * @return {@code true} if the stage ran; {@code false} when skipped or cancelled
   */
  public static boolean run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || !job.routerSettings.isLengthTuningEnabled()) {
      return false;
    }
    BooleanSupplier stopRequested = () -> job.thread != null && job.thread.isStopRequested();
    if (stopRequested.getAsBoolean()) {
      return false;
    }

    var lengthReport = PostRouteLengthTuner.tune(job.board, stopRequested);
    var groupReport = MatchedGroupTuner.tune(job.board, stopRequested);
    var skewReport = DifferentialPairSkewTuner.tune(job.board, stopRequested);

    if (skewReport.bumpsInserted() > 0
        || lengthReport.totalMeandersInserted() > 0
        || groupReport.totalMeandersInserted() > 0) {
      job.logInfo(
          String.format(
              "Length tuning completed: inserted %d single-net meander(s) (%.3f mm), "
                  + "%d matched-group meander(s) (%.3f mm), and %d diff-pair skew bump(s) (%.3f"
                  + " mm).",
              lengthReport.totalMeandersInserted(),
              lengthReport.totalLengthAddedMm(),
              groupReport.totalMeandersInserted(),
              groupReport.totalLengthAddedMm(),
              skewReport.bumpsInserted(),
              skewReport.totalSkewCompensatedMm()));
    }
    return true;
  }
}
