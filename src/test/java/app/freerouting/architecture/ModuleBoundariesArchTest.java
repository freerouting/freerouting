package app.freerouting.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Architectural boundaries for major Freerouting modules.
 *
 * <p>The rules are grouped in two buckets:
 *
 * <ul>
 *   <li>Strict boundaries already expected to hold.
 *   <li>Strict boundaries that prevent architectural drift.
 * </ul>
 */
class ModuleBoundariesArchTest {

  /**
   * Pipeline + headless-support packages that must stay independent of the GUI layer, Swing, and
   * AWT types. See the SoC plan §1.1 (D15).
   */
  private static final String[] PIPELINE_SUPPORT_PACKAGES = {
    "app.freerouting.board..",
    "app.freerouting.rules..",
    "app.freerouting.autoroute..",
    "app.freerouting.drc..",
    "app.freerouting.geometry..",
    "app.freerouting.datastructures..",
    "app.freerouting.settings..",
    "app.freerouting.logger..",
    "app.freerouting.debug..",
    "app.freerouting.util..",
    "app.freerouting.io..",
    "app.freerouting.core..",
    "app.freerouting.analytics..",
    "app.freerouting.cli..",
    "app.freerouting.startup.."
  };

  /**
   * Packages included in the headless {@code freerouting-core} artifact (excluding legacy {@code
   * app.freerouting.core.Session}).
   */
  private static final String[] CORE_ARTIFACT_PACKAGES = {
    "app.freerouting.autoroute..",
    "app.freerouting.board..",
    "app.freerouting.constants..",
    "app.freerouting.core..",
    "app.freerouting.datastructures..",
    "app.freerouting.debug..",
    "app.freerouting.drc..",
    "app.freerouting.geometry..",
    "app.freerouting.io..",
    "app.freerouting.logger..",
    "app.freerouting.rules..",
    "app.freerouting.settings..",
    "app.freerouting.util.."
  };

  private JavaClasses importMainClasses() {
    return new ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("app.freerouting..");
  }

  @Test
  void algorithmicFoundationsMustStayIndependentFromUiAndApiLayers() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.rules..",
            "app.freerouting.drc..",
            "app.freerouting.geometry..",
            "app.freerouting.datastructures..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.gui..", "app.freerouting.gui.interactive..", "app.freerouting.api..")
        .check(classes);
  }

  @Test
  void settingsLoggerAndDebugMustStayIndependentFromUiAndApiLayers() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.settings..", "app.freerouting.logger..", "app.freerouting.debug..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.gui..",
            "app.freerouting.gui.interactive..",
            "app.freerouting.api..",
            "app.freerouting.management..",
            "app.freerouting.analytics..")
        .check(classes);
  }

  @Test
  void apiAndManagementMustNotDependOnGuiBoardManagerOrInteractiveStateMachine() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.api..", "app.freerouting.management..", "app.freerouting.analytics..")
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("app.freerouting.gui.workspace.GuiBoardManager")
        .orShould()
        .dependOnClassesThat()
        .haveFullyQualifiedName("app.freerouting.gui.interactive.InteractiveState")
        .check(classes);
  }

  @Test
  void coreBoardAutorouteMustNotDependOnGuiOrInteractive() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.core..", "app.freerouting.board..", "app.freerouting.autoroute..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.gui..", "app.freerouting.gui.interactive..")
        .check(classes);
  }

  @Test
  void apiAndManagementShouldNotDependOnGuiEnumsOrTypes() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.api..", "app.freerouting.management..", "app.freerouting.analytics..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.gui..", "app.freerouting.gui.rendering..")
        .check(classes);
  }

  @Test
  void coreShouldNotUseGuiBoardManagerDirectly() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAPackage("app.freerouting.core..")
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("app.freerouting.gui.workspace.GuiBoardManager")
        .orShould()
        .dependOnClassesThat()
        .haveFullyQualifiedName("app.freerouting.gui.interactive.InteractiveState")
        .because("core services should stay headless-ready and not require GUI manager types")
        .check(classes);
  }

  @Test
  void guiStateMachineShouldOnlyBeUsedFromGuiAndInteractiveLayers() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideOutsideOfPackages("app.freerouting.gui..", "app.freerouting.gui.interactive..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("app.freerouting.gui.interactive..")
        .because(
            "interactive is a GUI-session state machine and should not leak to"
                + " headless/service modules")
        .check(classes);
  }

  @Test
  void specctraParserInternalsShouldNotLeakOutsideIoSpecctra() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideOutsideOfPackage("app.freerouting.io..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("app.freerouting.io.specctra.parser..")
        .because(
            "specctra parser internals are implementation details; only io packages"
                + " (specctra, kicad) may access them")
        .check(classes);
  }

  // ----------------------------------------------------------------------------------------------
  // SoC GUI separation & accessibility (plan §1.1 / §12). Added in Phase 1.
  // Strict rules stay green as the GUI/headless separation evolves.
  // ----------------------------------------------------------------------------------------------

  /**
   * F1 (strict): pipeline/support packages must not depend on Swing. The text and file-conversion
   * boundaries are enforced here so headless routing remains safe.
   */
  @Test
  void pipelineMustNotDependOnSwing() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("javax.swing..")
        .because("pipeline/support packages must stay headless-safe and must not use Swing (D15)")
        .check(classes);
  }

  /**
   * F2 (strict): pipeline/support packages must not depend on any AWT types ({@code java.awt..}).
   * Rendering, font, and UI concerns belong to the GUI layer.
   */
  @Test
  void pipelineMustNotDependOnAwtTypes() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("java.awt..")
        .because(
            "pipeline/support packages must stay decoupled from java.desktop / AWT (D15); AWT"
                + " types are GUI concerns")
        .check(classes);
  }

  /** F3 (strict): pipeline code must not depend on GUI rendering. */
  @Test
  void boardAndAutorouteMustNotDependOnGuiRendering() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.board..", "app.freerouting.autoroute..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.gui.rendering..")
        .because("domain must not paint; rendering is owned by the GUI layer (D10/D26)")
        .check(classes);
  }

  /**
   * R4 (strict): workspace, interactive, and rendering must stay acyclic with each other.
   *
   * <p>Phase 8 split {@code gui.board}, {@code gui.windows.*}, {@code gui.menus}, and {@code
   * gui.controls} out of the root {@code gui} package. Those Swing owner/window packages retain
   * bidirectional {@code BoardFrame} references and are therefore excluded from this slice rule.
   * Cycle freedom among {@code gui.workspace}, {@code gui.interactive}, and {@code gui.rendering}
   * remains the D27/D30 invariant.
   */
  @Test
  void guiSlicesMustBeFreeOfCycles() {
    JavaClasses classes = importMainClasses();
    slices()
        .matching("app.freerouting.gui.(workspace|interactive|rendering)..")
        .should()
        .beFreeOfCycles()
        .allowEmptyShould(true)
        .check(classes);
  }

  /** D27/D30: the workspace facade must never name concrete interactive states. */
  @Test
  void guiWorkspaceMustNotDependOnConcreteInteractiveStates() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.gui.workspace..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.gui.interactive..")
        .because("workspace owns opaque handles; views bootstrap concrete states (D27/D30)")
        .check(classes);
  }

  /** Background workspace workers may publish events, but must not reach Swing or window owners. */
  @Test
  void guiWorkspaceWorkersMustUseWorkspacePortsForPresentation() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .haveFullyQualifiedName("app.freerouting.gui.workspace.session.InteractiveActionThread")
        .or()
        .haveFullyQualifiedName("app.freerouting.gui.workspace.progress.GuiRoutingJobWorker")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "javax.swing..",
            "app.freerouting.gui.board.BoardFrame",
            "app.freerouting.gui.board.BoardPanel",
            "app.freerouting.gui.workspace.GuiBoardManager")
        .because(
            "background workers must publish workspace events; only the EDT adapter may reach Swing"
                + " or window-owned GUI state")
        .check(classes);
  }

  /**
   * R5 (strict): pipeline/support packages must not depend on the GUI layer. Currently green
   * (io/util gap closed); complements the narrower existing rules.
   */
  @Test
  void pipelineMustNotDependOnGui() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.gui..")
        .because("pipeline/support packages must not depend on the GUI layer (SoC plan §1.1)")
        .check(classes);
  }

  @Test
  void cliAndStartupMustStayIndependentFromUiAndApiServers() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.cli..", "app.freerouting.startup..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.gui..",
            "app.freerouting.api..",
            "app.freerouting.management..",
            "javax.swing..")
        .because(
            "CLI and startup modules must remain clean of GUI, management, and embedded API"
                + " server dependencies for native image compilation")
        .check(classes);
  }

  @Test
  void applicationMustNotDependOnJavaBeans() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAPackage("app.freerouting..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("java.beans..")
        .because(
            "settings and GUI property change events use pure-Java app.freerouting.settings types"
                + " instead of java.desktop's java.beans")
        .check(classes);
  }

  @Test
  void pipelineAndSettingsMustNotDependOnManagementMxBeans() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("java.lang.management..", "com.sun.management..")
        .because(
            "core pipeline and settings packages must use RuntimeTelemetryProvider instead of"
                + " java.management / jdk.management MXBeans")
        .check(classes);
  }

  @Test
  void fanoutMustNotDependOnGuiOrApi() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAPackage("app.freerouting.autoroute.fanout..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.gui..", "app.freerouting.api..", "app.freerouting.management..")
        .because("fanout engine must remain decoupled from GUI and API orchestration layers")
        .check(classes);
  }

  @Test
  void coreFacadeMustNotDependOnManagementOrGui() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAPackage("app.freerouting.core.facade..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.gui..",
            "app.freerouting.management..",
            "app.freerouting.api..",
            "app.freerouting.cli..",
            "app.freerouting.startup..",
            "app.freerouting.analytics..")
        .because(
            "the in-memory headless facade must remain decoupled from GUI, session managers, API,"
                + " CLI, startup, and analytics")
        .check(classes);
  }

  @Test
  void pipelineAndSupportMustNotDependOnApiOrServerFrameworks() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.api..", "org.eclipse.jetty..", "org.glassfish.jersey..", "jakarta..")
        .because(
            "core pipeline and headless support packages must stay independent of the REST API"
                + " and embedded HTTP server frameworks")
        .check(classes);
  }

  @Test
  void coreArtifactPackagesMustNotDependOnOuterLayersOrAnalytics() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(CORE_ARTIFACT_PACKAGES)
        .and()
        .doNotHaveFullyQualifiedName("app.freerouting.core.Session")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.management..",
            "app.freerouting.analytics..",
            "app.freerouting.cli..",
            "app.freerouting.startup..",
            "com.google.cloud..",
            "com.google.api..",
            "com.google.auth..")
        .orShould()
        .dependOnClassesThat()
        .haveFullyQualifiedName("app.freerouting.Freerouting")
        .because(
            "freerouting-core artifact packages must remain self-contained without management,"
                + " analytics, CLI, startup, or main-app entry-point dependencies")
        .check(classes);
  }

  @Test
  void pipelineAndSupportMustNotDependOnRemainingDesktopOrHeavyJdkModules() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(PIPELINE_SUPPORT_PACKAGES)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "javax.imageio..",
            "javax.print..",
            "javax.sound..",
            "javax.accessibility..",
            "javax.naming..",
            "java.sql..",
            "java.rmi..")
        .because(
            "pipeline/support packages must avoid remaining java.desktop, JNDI, SQL, and RMI"
                + " dependencies for native image and WASM readiness")
        .check(classes);
  }

  @Test
  void coreDomainAndFacadeMustNotDependOnNetworking() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.board..",
            "app.freerouting.autoroute..",
            "app.freerouting.drc..",
            "app.freerouting.geometry..",
            "app.freerouting.rules..",
            "app.freerouting.io..",
            "app.freerouting.core.facade..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("java.net..", "java.net.http..")
        .because(
            "core domain, I/O, and headless facade must not perform network I/O (only"
                + " VersionChecker in util may use networking)")
        .check(classes);
  }

  @Test
  void coreDomainLayersMustRespectDownwardDependencies() {
    JavaClasses classes = importMainClasses();

    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.geometry..", "app.freerouting.datastructures..")
        .and()
        .doNotHaveFullyQualifiedName("app.freerouting.datastructures.UndoableObjects")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.board..",
            "app.freerouting.rules..",
            "app.freerouting.drc..",
            "app.freerouting.autoroute..",
            "app.freerouting.io..",
            "app.freerouting.core..")
        .because("geometry and datastructures are foundational and must not depend upward")
        .check(classes);

    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.board..", "app.freerouting.rules..")
        .and()
        .doNotHaveFullyQualifiedName("app.freerouting.board.state.Communication")
        .and()
        .doNotHaveFullyQualifiedName("app.freerouting.rules.NetMeanderConstraint")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.io..", "app.freerouting.core.facade..")
        .because("board and rules must not depend on file I/O or the headless facade")
        .check(classes);

    noClasses()
        .that()
        .resideInAnyPackage("app.freerouting.autoroute..", "app.freerouting.drc..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("app.freerouting.io.specctra..", "app.freerouting.core.facade..")
        .because("autoroute and drc must not depend on Specctra I/O or the headless facade")
        .check(classes);
  }

  @Test
  void coreEngineAndIoMustNotUseReflection() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.board..",
            "app.freerouting.autoroute..",
            "app.freerouting.drc..",
            "app.freerouting.geometry..",
            "app.freerouting.rules..",
            "app.freerouting.io..",
            "app.freerouting.core.facade..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("java.lang.reflect..")
        .because(
            "the routing engine, geometry, I/O, and facade must remain reflection-free for AOT"
                + " and WASM compilation")
        .check(classes);
  }

  @Test
  void coreEngineAndFacadeMustNotDependOnSwaggerAnnotations() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAnyPackage(
            "app.freerouting.autoroute..",
            "app.freerouting.board..",
            "app.freerouting.geometry..",
            "app.freerouting.rules..",
            "app.freerouting.core.facade..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("io.swagger..")
        .because("OpenAPI/Swagger annotations must not spread into the routing engine or facade")
        .check(classes);
  }

  @Test
  void signalIntegrityMustStayIndependentFromAutorouteGuiAndApi() {
    JavaClasses classes = importMainClasses();
    noClasses()
        .that()
        .resideInAPackage("app.freerouting.board.signalintegrity..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "app.freerouting.autoroute..",
            "app.freerouting.gui..",
            "app.freerouting.gui.interactive..",
            "app.freerouting.api..",
            "app.freerouting.management..")
        .because(
            "board.signalintegrity must remain a standalone, routing-engine-agnostic subsystem")
        .check(classes);
  }
}
