package app.freerouting.autoroute.pipeline;

import app.freerouting.board.optimize.ViaOptimizer;
import app.freerouting.core.RoutingJob;

/**
 * Stage 4 ({@link app.freerouting.core.RoutingStage#VIA_DEMOTION}): reduces PCB fabrication cost by
 * replacing expensive blind and buried vias with cheaper through-hole (or lower-cost span) vias
 * wherever clearance permits.
 *
 * <p>Executes a deterministic post-route scan ordered by item ID via {@link
 * ViaOptimizer#demoteExpensiveVias}, applying strict cost-reduction replacements ({@code
 * candidateCost < currentCost}) validated against the net class's trace clearance class.
 *
 * <p>Guardrail: zero new DRC violations or unrouted connections; never increases via cost.
 */
public final class ViaDemotionStage {

  private ViaDemotionStage() {}

  /**
   * Executes post-route via demotion when enabled for the job.
   *
   * @param job the active routing job
   * @return {@code true} if the stage performed modifications; {@code false} when skipped
   */
  public static boolean run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || (job.thread != null && job.thread.isStopRequested())) {
      return false;
    }
    int demoted =
        ViaOptimizer.demoteExpensiveVias(
            job.board,
            job.routerSettings.getBlindViasAllowed(),
            job.routerSettings.getBuriedViasAllowed(),
            job.routerSettings.getViaCosts(),
            job.routerSettings.getBlindViaCosts(),
            job.routerSettings.getBuriedViaCosts());
    if (demoted > 0) {
      job.logDebug("Demoted " + demoted + " partial-span via(s) to strictly cheaper via(s).");
      return true;
    }
    return false;
  }
}
