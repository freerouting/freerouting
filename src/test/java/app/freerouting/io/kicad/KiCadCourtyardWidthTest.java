package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.facade.HeadlessRoutingSession;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntVector;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.AreaTraceRules;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Courtyard-scoped track width and clearance rules on a small synthetic board. */
class KiCadCourtyardWidthTest {

  // U1 at (10, -10) mm: pad 1 between two foreign pads 0.8 mm away; J1 at (30, -10) mm.
  private static final String DSN =
      """
      (pcb synthetic
        (parser (string_quote ") (space_in_quoted_tokens on) (host_cad "KiCad's Pcbnew"))
        (resolution um 10)
        (unit um)
        (structure
          (layer F.Cu (type signal)) (layer B.Cu (type signal))
          (boundary (path pcb 0 0 0 40000 0 40000 -20000 0 -20000 0 0))
          (via V) (rule (width 200) (clearance 200)))
        (placement
          (component CHIP (place U1 10000 -10000 front 0))
          (component ONE (place J1 30000 -10000 front 0))
          (component ONE (place C1 20000 -16000 front 0)))
        (library
          (image CHIP (pin P 1 0 0) (pin P 2 0 800) (pin P 3 0 -800))
          (image ONE (pin P 1 0 0))
          (padstack P (shape (rect F.Cu -600 -200 600 200)) (attach off))
          (padstack V (shape (circle F.Cu 600)) (shape (circle B.Cu 600)) (attach off)))
        (network
          (net SIG (pins U1-1 J1-1))
          (net A (pins U1-2))
          (net B (pins U1-3 C1-1))
          (class kicad_default A B (circuit (use_via V)) (rule (width 200) (clearance 200)))
          (class WIDE,LONG SIG (circuit (use_via V)) (rule (width 800) (clearance 500)))))
      """;

  private static final String PCB =
      "(kicad_pcb (version 20260206)"
          + footprint("U1", 10, 10, -2, -2, 2, 2)
          + footprint("J1", 30, 10, -1, -1, 1, 1)
          + footprint("C1", 20, 16, -1, -0.5, 3, 0.5)
          + ")";

  private static final String OUT =
      "(!A.intersectsCourtyard('U*') && !A.intersectsCourtyard('C*'))";
  private static final String IN = "(A.intersectsCourtyard('U*') || A.intersectsCourtyard('C*'))";

  private static final String RULES =
      "(version 1)"
          + "(rule outside (layer \"F.Cu\") (constraint track_width (min 1.0mm) (opt 1.0mm))"
          + " (condition \"A.NetClass == 'WIDE' && "
          + OUT
          + "\"))"
          + "(rule inside (layer \"F.Cu\") (constraint track_width (min 0.2mm) (opt 0.3mm))"
          + " (condition \"A.NetClass == 'WIDE' && "
          + IN
          + "\"))"
          + "(rule gap (constraint clearance (min 0.5mm))"
          + " (condition \"A.NetClass == 'WIDE' && !A.intersectsCourtyard('U*')"
          + " && !B.intersectsCourtyard('U*')\"))"
          + "(rule tight (constraint clearance (min 0.15mm))"
          + " (condition \"A.intersectsCourtyard('U*') || B.intersectsCourtyard('U*')\"))";

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  private static String footprint(
      String ref, double x, double y, double x0, double y0, double x1, double y1) {
    return String.format(
        Locale.ROOT,
        "(footprint \"Lib:F\" (layer \"F.Cu\") (at %s %s) (property \"Reference\" \"%s\" (at 0 0)"
            + " (layer \"F.SilkS\")) (fp_rect (start %s %s) (end %s %s) (stroke (width 0.05) (type"
            + " solid)) (layer \"F.CrtYd\")))",
        x,
        y,
        ref,
        x0,
        y0,
        x1,
        y1);
  }

  private static RoutingBoard board() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8)), null, null);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static KiCadDesignRulesTranslator.Result apply(RoutingBoard board, String rules) {
    return KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(rules, "t.kicad_dru"),
        KiCadCourtyards.parse(PCB, "t.kicad_pcb"));
  }

  private static int mm(RoutingBoard board, double mm) {
    return (int) Math.round(board.communication.physicalToBoard(mm * 1000, Unit.UM));
  }

  private static int net(RoutingBoard board, String name) {
    return board.rules.nets.get(name, 1).netNumber;
  }

  /** The zone at a point in KiCad millimetres. */
  private static AreaTraceRules.Zone zone(
      RoutingBoard board, AreaTraceRules.LayerRule rule, double x, double y) {
    return rule.zoneAt(mm(board, x), -mm(board, y));
  }

  @Test
  void readsOutsideAndInsideWidthsAndClearance() {
    RoutingBoard board = board();
    KiCadDesignRulesTranslator.Result result = apply(board, RULES);
    assertEquals(2, result.translatedWidthRules(), result.warnings().toString());
    assertTrue(
        result.warnings().stream().noneMatch(w -> w.contains("track_width")),
        result.warnings().toString());
    int sig = net(board, "SIG");
    assertEquals(mm(board, 0.5), board.rules.getTraceHalfWidth(sig, 0));
    assertEquals(mm(board, 0.4), board.rules.getTraceHalfWidth(sig, 1));
    AreaTraceRules rules = board.rules.getAreaTraceRules();
    assertNull(rules.get(sig, 1));
    assertNull(rules.forNet(net(board, "B")));
    AreaTraceRules.LayerRule rule = rules.get(sig, 0);
    assertEquals(mm(board, 0.5), rule.outsideMinHalfWidth);
    assertNull(zone(board, rule, 20, 10));
    assertNull(zone(board, rule, 30, 10));
    AreaTraceRules.Zone chip = zone(board, rule, 10, 10);
    assertEquals(mm(board, 0.15), chip.preferredHalfWidth);
    assertEquals(mm(board, 0.1), chip.minHalfWidth);
    AreaTraceRules.Zone cap = zone(board, rule, 22, 16);
    assertNotNull(cap);
    assertEquals(-1, cap.clearanceClass);
    var matrix = board.rules.clearanceMatrix;
    assertEquals(
        mm(board, 0.15), matrix.getValue(chip.clearanceClass, chip.clearanceClass, 0, false));
    assertEquals(
        mm(board, 0.5),
        matrix.getValue(chip.baseClearanceClass, chip.baseClearanceClass, 0, false));
  }

  @Test
  void warnsAboutRulesThatCannotBeRead() {
    RoutingBoard board = board();
    KiCadDesignRulesTranslator.Result result =
        apply(
            board,
            "(version 1)"
                + "(rule bad (constraint track_width (min 0.2mm))"
                + " (condition \"A.intersectsCourtyard('U*') && A.Length < 2mm\"))"
                + "(rule layer (layer \"X.Cu\") (constraint track_width (min 0.2mm))"
                + " (condition \"A.intersectsCourtyard('U*')\"))"
                + "(rule none (constraint track_width (min 0.2mm))"
                + " (condition \"A.intersectsCourtyard('Q*')\"))"
                + "(rule value (constraint track_width (min abc))"
                + " (condition \"A.intersectsCourtyard('U*')\"))");
    String warnings = String.join("\n", result.warnings());
    assertTrue(warnings.contains("rule 'bad': "), warnings);
    assertTrue(warnings.contains("constraint track_width not translated"), warnings);
    assertTrue(warnings.contains("rule 'layer': layer 'X.Cu'"), warnings);
    assertTrue(warnings.contains("'Q*' names no usable courtyard"), warnings);
    assertTrue(warnings.contains("rule 'value': "), warnings);

    KiCadDesignRulesTranslator.Result noBoard =
        KiCadDesignRulesTranslator.apply(board(), KiCadDesignRules.parse(RULES, "t.kicad_dru"));
    assertTrue(
        noBoard.warnings().stream().anyMatch(w -> w.contains("without the KiCad board")),
        noBoard.warnings().toString());
  }

  @Test
  void boardsWithoutCourtyardRulesAreUnchanged() {
    RoutingBoard board = board();
    KiCadDesignRulesTranslator.Result result =
        apply(board, "(version 1)(rule w (constraint track_width (min 1mm)))");
    assertNull(board.rules.getAreaTraceRules());
    assertEquals(mm(board, 0.4), board.rules.getTraceHalfWidth(net(board, "SIG"), 0));
    assertTrue(result.warnings().getFirst().contains("not translated"));
  }

  @Test
  void areasFollowMovedComponents() {
    RoutingBoard board = board();
    apply(board, RULES);
    Component c1 = board.components.get("C1");
    c1.translateBy(new IntVector(mm(board, 5), mm(board, 2)));
    c1.turn90Degree(1, c1.getLocation().toFloat().round());
    AreaTraceRules.follow(board);
    RoutingBoard copy = board.deepCopy();
    AreaTraceRules.LayerRule rule = copy.rules.getAreaTraceRules().get(net(copy, "SIG"), 0);
    assertNull(zone(copy, rule, 22, 16));
    // turned counterclockwise: the long side now points up from (25, 14)
    assertNotNull(zone(copy, rule, 25, 11.5));
    assertNull(zone(copy, rule, 27, 14));
  }

  @Test
  void splitsSegmentsAtTheAreaEdge() {
    RoutingBoard board = board();
    apply(board, RULES);
    AreaTraceRules.LayerRule rule = board.rules.getAreaTraceRules().get(net(board, "SIG"), 0);
    List<AreaTraceRules.LayerRule.Span> spans =
        rule.split(
            mm(board, 10), -mm(board, 10), mm(board, 20), -mm(board, 10), mm(board, 0.5), 10);
    assertEquals(2, spans.size());
    assertNotNull(spans.get(0).zone());
    assertEquals(0.25, spans.get(0).to(), 1e-6);
    assertNull(spans.get(1).zone());
  }

  @Test
  void routesNarrowInsideAndWideOutside() {
    RoutingBoard board = board();
    apply(board, RULES);
    int sig = net(board, "SIG");
    var settings = new DefaultSettings().getSettings();
    settings.applyBoardSpecificOptimizations(board);
    Pin from =
        board.getPins().stream()
            .filter(p -> p.componentName().equals("U1") && p.containsNet(sig))
            .findFirst()
            .orElseThrow();
    var control =
        new AutorouteControl(
            board, sig, settings, settings.getViaCosts(), settings.getTraceCosts());
    control.viasAllowed = false;
    var engine =
        board.initAutoroute(sig, control.traceClearanceClassIndex, null, new TimeLimit(20000));
    board.startMarkingChangedArea();
    var result =
        engine.autorouteConnection(
            from.getConnectedSet(sig),
            from.getUnconnectedSet(sig),
            control,
            new TreeSet<>(),
            new LinkedHashMap<>());
    assertEquals(AutorouteAttemptState.ROUTED, result.state, result.details);
    boolean narrow = false;
    boolean wide = false;
    for (Trace trace : board.getTraces()) {
      if (trace.getHalfWidth() < mm(board, 0.5)) {
        narrow = true;
        assertTrue(trace.getHalfWidth() >= mm(board, 0.1));
        for (FloatPoint p : ((PolylineTrace) trace).polyline().cornerApproxArr()) {
          assertTrue(p.x <= mm(board, 12.8) && p.x >= mm(board, 7.2), "narrow copper at " + p);
        }
      } else {
        wide = true;
      }
    }
    assertTrue(narrow);
    assertTrue(wide);
  }

  @Test
  void appliesToKiCadJsonInput() throws Exception {
    String json =
        """
        {"designName": "t", "unit": "MM", "resolution": 10000.0,
         "layers": [{"index": 0, "name": "F.Cu", "type": "signal"},
                    {"index": 1, "name": "B.Cu", "type": "signal"}],
         "netClasses": [{"name": "WIDE,LONG", "clearance": 0.5, "traceWidth": 0.8,
                         "viaDiameter": 0.6, "viaDrill": 0.3, "netNames": ["SIG"]}],
         "nets": [{"id": 1, "name": "SIG", "className": "WIDE,LONG", "containsPlane": false}],
         "outline": {"corners": [{"x": 0, "y": 0}, {"x": 40, "y": 0}, {"x": 40, "y": 20},
                                 {"x": 0, "y": 20}]},
         "components": [
          {"reference": "U1", "footprint": "Lib:F", "position": {"x": 10, "y": 10},
           "rotation": 0, "layer": "F.Cu",
           "pads": [{"name": "1", "netName": "SIG", "shape": "rect", "size": {"x": 1, "y": 0.4},
                     "offset": {"x": 0, "y": 0}, "layers": ["F.Cu"]}]},
          {"reference": "J1", "footprint": "Lib:F", "position": {"x": 30, "y": 10},
           "rotation": 0, "layer": "F.Cu",
           "pads": [{"name": "1", "netName": "SIG", "shape": "rect", "size": {"x": 1, "y": 0.4},
                     "offset": {"x": 0, "y": 0}, "layers": ["F.Cu"]}]}]}
        """;
    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designBytes(json.getBytes(StandardCharsets.UTF_8))
            .designName("t.json")
            .kicadDesignRulesContent(RULES)
            .kicadDesignRulesName("t.kicad_dru")
            .kicadBoardBytes(PCB.getBytes(StandardCharsets.UTF_8))
            .kicadBoardName("t.kicad_pcb")
            .prepare();
    RoutingBoard board = session.board();
    int sig = net(board, "SIG");
    assertNotNull(board.rules.getAreaTraceRules());
    assertEquals(mm(board, 0.5), board.rules.getTraceHalfWidth(sig, 0));
    AreaTraceRules.LayerRule rule = board.rules.getAreaTraceRules().get(sig, 0);
    assertNotNull(zone(board, rule, 10, 10));
    assertFalse(zone(board, rule, 10, 10).clearanceClass < 0);
  }
}
