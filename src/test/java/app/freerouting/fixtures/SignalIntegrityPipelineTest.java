package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.signalintegrity.BoardFieldContext;
import app.freerouting.board.signalintegrity.ElectrostaticRepulsionRule;
import app.freerouting.board.signalintegrity.TraceSpreadingOptimizer;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.SignalIntegritySettings;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.util.Collection;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * End-to-end Stage 6 ({@code SignalIntegrityStage}) pipeline, feature-flag, determinism, CLI
 * plumbing, wire-length budget, and DRC safety tests.
 */
class SignalIntegrityPipelineTest extends RoutingFixtureTest {

  private static TestingSettings createBoundedSettings(
      boolean signalIntegrityEnabled, double repulsionWeight) {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(2);
    settings.setJobTimeoutString("00:01:00");
    if (settings.getSettings().optimizer == null) {
      settings.getSettings().optimizer = new app.freerouting.settings.OptimizerSettings();
    }
    settings.getSettings().optimizer.enabled = true;
    settings.getSettings().signalIntegrity = new SignalIntegritySettings();
    settings.getSettings().signalIntegrity.enabled = signalIntegrityEnabled;
    settings.getSettings().signalIntegrity.gridResolutionMm = 0.5;
    settings.getSettings().signalIntegrity.maxIterations = 4;
    settings.getSettings().signalIntegrity.repulsionWeight = repulsionWeight;
    settings.getSettings().signalIntegrity.maxLengthOverheadRatio = 0.05;
    return settings;
  }

  @Test
  void disabledSignalIntegrityMatchesZeroWeightOutputDeterministicallyAndCleanly() {
    FRLogger.granularTraceEnabled = false;

    RoutingJob baselineJob =
        getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(false, 0.0));
    long baselineStart = System.nanoTime();
    runRoutingJob(baselineJob);
    long baselineNanos = System.nanoTime() - baselineStart;
    Collection<ClearanceViolation> baselineViolations =
        new DesignRulesChecker(baselineJob.board, null).getAllClearanceViolations();
    assertTrue(baselineViolations.isEmpty(), "Baseline run must have 0 DRC violations");

    RoutingJob zeroWeightJob1 =
        getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(true, 0.0));
    long siStart1 = System.nanoTime();
    runRoutingJob(zeroWeightJob1);
    long siNanos1 = System.nanoTime() - siStart1;
    Collection<ClearanceViolation> siViolations1 =
        new DesignRulesChecker(zeroWeightJob1.board, null).getAllClearanceViolations();
    assertTrue(siViolations1.isEmpty(), "Zero-weight SI run #1 must have 0 DRC violations");

    RoutingJob zeroWeightJob2 =
        getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(true, 0.0));
    runRoutingJob(zeroWeightJob2);
    assertTrue(
        new DesignRulesChecker(zeroWeightJob2.board, null).getAllClearanceViolations().isEmpty(),
        "Zero-weight SI run #2 must have 0 DRC violations");

    assertEquals(
        baselineJob.board.routingLedger().incompleteCount(),
        zeroWeightJob1.board.routingLedger().incompleteCount(),
        "Zero-weight SI pass must not alter incomplete connection count");
    assertEquals(
        baselineJob.board.getHash(),
        zeroWeightJob1.board.getHash(),
        "Zero-weight SI pass must preserve exact board hash");
    assertEquals(
        zeroWeightJob1.board.getHash(),
        zeroWeightJob2.board.getHash(),
        "Repeated SI runs must be 100% deterministic");

    BoardFieldContext ctx = BoardFieldContext.fromBoard(zeroWeightJob1.board, 0.5);
    double totalEnergy =
        ElectrostaticRepulsionRule.INSTANCE.evaluateBoard(zeroWeightJob1.board, ctx);
    TraceSpreadingOptimizer.Result directPass =
        TraceSpreadingOptimizer.run(
            zeroWeightJob1.board, zeroWeightJob1.routerSettings.signalIntegrity, null);

    FRLogger.info(
        String.format(
            Locale.US,
            "SignalIntegrity benchmark [Issue508-DAC2020_bm01]: baseline=%.2f ms, si=%.2f ms, "
                + "directPass=%.3f ms, energy=%.4f, drc=%d",
            baselineNanos / 1e6,
            siNanos1 / 1e6,
            directPass.elapsedNanos() / 1e6,
            totalEnergy,
            siViolations1.size()));
  }

  @Test
  void cliFlagsMapToSignalIntegritySettingsViaSnakeCase() {
    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.signal_integrity.enabled=true",
              "--router.signal_integrity.grid_resolution_mm=0.25",
              "--router.signal_integrity.max_iterations=12",
              "--router.signal_integrity.repulsion_weight=1.5",
              "--router.signal_integrity.max_length_overhead_ratio=0.03",
              "--router.signal_integrity.enable_coupled_operators=true"
            });

    var si = cli.getSettings().signalIntegrity;
    assertNotNull(si);
    assertTrue(Boolean.TRUE.equals(si.enabled));
    assertEquals(0.25, si.gridResolutionMm);
    assertEquals(12, si.maxIterations);
    assertEquals(1.5, si.repulsionWeight);
    assertEquals(0.03, si.maxLengthOverheadRatio);
    assertTrue(Boolean.TRUE.equals(si.enableCoupledOperators));
  }

  @Test
  void defaultSettingsDisablesSignalIntegrityByDefault() {
    var defaults = new DefaultSettings().getSettings();
    assertNotNull(defaults.signalIntegrity);
    assertFalse(Boolean.TRUE.equals(defaults.signalIntegrity.enabled));
    assertFalse(Boolean.TRUE.equals(defaults.signalIntegrity.enableCoupledOperators));
    assertEquals(0.5, defaults.signalIntegrity.gridResolutionMm);
    assertEquals(8, defaults.signalIntegrity.maxIterations);
    assertEquals(1.0, defaults.signalIntegrity.repulsionWeight);
    assertEquals(0.05, defaults.signalIntegrity.maxLengthOverheadRatio);
  }

  @Test
  void traceSpreadingPipelineIsDeterministicDrcCleanAndWithinLengthBudget() {
    FRLogger.granularTraceEnabled = false;
    RoutingJob baseline =
        getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(false, 0.0));
    runRoutingJob(baseline);
    double baselineLength = baseline.board.getStatistics().traces.totalWeightedLength;

    RoutingJob job1 = getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(true, 1.0));
    runRoutingJob(job1);

    RoutingJob job2 = getRoutingJob("Issue508-DAC2020_bm01.dsn", createBoundedSettings(true, 1.0));
    runRoutingJob(job2);

    assertTrue(
        new DesignRulesChecker(job1.board, null).getAllClearanceViolations().isEmpty(),
        "SignalIntegrity run #1 must have 0 DRC violations");
    assertTrue(
        new DesignRulesChecker(job2.board, null).getAllClearanceViolations().isEmpty(),
        "SignalIntegrity run #2 must have 0 DRC violations");
    assertEquals(
        job1.board.getHash(),
        job2.board.getHash(),
        "Repeated SignalIntegrity runs must be 100% deterministic");
    assertTrue(
        job1.board.getStatistics().traces.totalWeightedLength <= baselineLength * 1.05 + 1e-6,
        "Total trace length must remain within the 5% overhead budget");
  }

  @Test
  void coupledOperatorsPipelineIsDeterministicDrcCleanAndWithinLengthBudget() {
    FRLogger.granularTraceEnabled = false;
    TestingSettings baseSettings = createBoundedSettings(false, 0.0);
    RoutingJob baseline = getRoutingJob("Issue508-DAC2020_bm01.dsn", baseSettings);
    runRoutingJob(baseline);
    double baselineLength = baseline.board.getStatistics().traces.totalWeightedLength;

    TestingSettings coupledSettings1 = createBoundedSettings(true, 1.0);
    coupledSettings1.getSettings().signalIntegrity.enableCoupledOperators = true;
    RoutingJob job1 = getRoutingJob("Issue508-DAC2020_bm01.dsn", coupledSettings1);
    runRoutingJob(job1);

    TestingSettings coupledSettings2 = createBoundedSettings(true, 1.0);
    coupledSettings2.getSettings().signalIntegrity.enableCoupledOperators = true;
    RoutingJob job2 = getRoutingJob("Issue508-DAC2020_bm01.dsn", coupledSettings2);
    runRoutingJob(job2);

    assertTrue(
        new DesignRulesChecker(job1.board, null).getAllClearanceViolations().isEmpty(),
        "Coupled operators run #1 must have 0 DRC violations");
    assertTrue(
        new DesignRulesChecker(job2.board, null).getAllClearanceViolations().isEmpty(),
        "Coupled operators run #2 must have 0 DRC violations");
    assertEquals(
        job1.board.getHash(),
        job2.board.getHash(),
        "Repeated coupled-operator runs must be 100% deterministic");
    assertTrue(
        job1.board.getStatistics().traces.totalWeightedLength <= baselineLength * 1.05 + 1e-6,
        "Total trace length must remain within the 5% overhead budget");
  }
}
