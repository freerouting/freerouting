package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.PadOval;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * The courtyard functions of .kicad_dru rules, evaluated against the courtyards of the KiCad board
 * for the copper the router does not move: mostly a KiCad 6 board whose locked GND tracks the DSN
 * writes {@code (type fix)}.
 */
class KiCadDesignRulesCourtyardTest {

  private static final String DIR = "Issue283-UnconnectedTracesUnderPads/";
  private static final String DSN = DIR + "Natural_Tone_Preamp.dsn";
  private static final String PCB = DIR + "Natural_Tone_Preamp.kicad_pcb";

  /** A fixed GND track from under U7 (SOIC-8) down to C7, 0.8 mm inside U7's courtyard. */
  private static final double[] UNDER_U7 = {136387, -101510};

  /** Its continuation to C7's pad, 0.05 mm clear of U7's courtyard. */
  private static final double[] BESIDE_U7 = {137438, -103478};

  /** A fixed GND track on the bottom, 30 mm from U7. */
  private static final double[] FAR_FROM_U7 = {170200, -98151.4};

  @Test
  void aRuleOnACourtyardReachesTheFixedCopperInsideAndNotTheFixedCopperOutside()
      throws IOException {
    BasicBoard board = loadBoard();

    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            board,
            rules(
                "(rule \"near_u7\" (condition \"A.intersectsCourtyard('U7')\")"
                    + " (constraint clearance (min 0.5mm)))"),
            KiCadCourtyards.read(TestFixtures.resolvePath(PCB)));
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                w ->
                    w.startsWith("rule 'near_u7': the courtyards are tested for the pins")
                        && w.contains("for the copper the router adds")),
        result.warnings().toString());

    Pin far = pin(board, "J25", "1");
    assertEquals(mm(board, 0.5), value(board, traceAt(board, UNDER_U7), far));
    assertEquals(mm(board, 0.5), value(board, pin(board, "U7", "1"), far));
    BasicBoard original = loadBoard();
    int design = value(original, traceAt(original, FAR_FROM_U7), pin(original, "J25", "1"));
    assertEquals(design, value(board, traceAt(board, BESIDE_U7), far));
    assertEquals(design, value(board, traceAt(board, FAR_FROM_U7), far));
    // a trace the router adds may pass under U7: the rule applies to it wherever it may match
    assertEquals(mm(board, 0.5), traceToPinValue(board, "GND", far));
  }

  @Test
  void aRuleThatLowersTheClearanceInACourtyardLowersItForTheFixedCopperOnly() throws IOException {
    BasicBoard original = loadBoard();
    int design = traceToPinValue(original, "GND", pin(original, "U7", "1"));
    BasicBoard board = loadBoard();

    KiCadDesignRulesTranslator.apply(
        board,
        rules(
            "(rule \"u7_escape\""
                + " (condition \"A.intersectsCourtyard('U7') && B.intersectsCourtyard('U7')\")"
                + " (constraint clearance (min 0.05mm)))"),
        KiCadCourtyards.read(TestFixtures.resolvePath(PCB)));

    Pin pad = pin(board, "U7", "1");
    assertEquals(mm(board, 0.05), value(board, traceAt(board, UNDER_U7), pad));
    // never less strict than KiCad: a trace the router adds may lie outside the courtyard
    assertEquals(design, traceToPinValue(board, "GND", pad));
    assertNotEquals(mm(board, 0.05), design);
  }

  @Test
  void aTraceTheRouterMayMoveIsNotTestedAgainstTheCourtyards() throws IOException {
    BasicBoard board =
        loadBoard(
            dsn ->
                dsn.replace(
                    "136387 -101510  136387 -102428)(net GND)(type fix))",
                    "136387 -101510  136387 -102428)(net GND))"));
    BasicBoard original = loadBoard();
    int design = traceToPinValue(original, "GND", pin(original, "U7", "1"));

    KiCadDesignRulesTranslator.apply(
        board,
        rules(
            "(rule \"u7_escape\""
                + " (condition \"A.intersectsCourtyard('U7') && B.intersectsCourtyard('U7')\")"
                + " (constraint clearance (min 0.05mm)))"),
        KiCadCourtyards.read(TestFixtures.resolvePath(PCB)));

    assertEquals(FixedState.UNFIXED, traceAt(board, UNDER_U7).getFixedState());
    assertEquals(design, value(board, traceAt(board, UNDER_U7), pin(board, "U7", "1")));
  }

  @Test
  void theFrontCourtyardOfAFootprintOnTheBottomHoldsThePinsKiCadExportsForIt() throws IOException {
    // KiCad saves the shapes of a footprint on the bottom flipped, and places them by its position
    // and angle alone (parsePCB_SHAPE in pcb_io_kicad_sexpr_parser.cpp). D34, a KiCad 8 diode
    // turned by -26 degrees, has its courtyard from x = -1.05 to 8.67 mm, its pins at x = 0 and
    // 7.62 mm; P1, a KiCad 4 pin header turned by 270 degrees, has it from y = 1.75 to -24.65 mm,
    // its pins from y = 0 to -22.86 mm. Mirrored in x, D34's courtyard would miss its pin 2;
    // mirrored in y, P1's would miss pins 3 to 10.
    assertPinsTouchTheFrontCourtyard(
        "Issue367-UltraFlactyl/UltraFlactyl", "D34", "ScottoKeebs_Components:Diode_DO-35", 2);
    assertPinsTouchTheFrontCourtyard(
        "PCBench-ESP-12-breakout", "P1", "Pin_Headers:Pin_Header_Straight_1x10", 10);
  }

  @Test
  void theEdgeOfACourtyardIsABandWhereTheContactIsUnknown() throws IOException {
    BasicBoard board = loadBoard();
    // the copper of the track under U7 ends at x = 136.4632 mm, from y = 101.51 to 102.428 mm
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + rect("CLEAR", 136.4932) // 0.03 mm away
                + rect("NEAR", 136.4732) // 0.01 mm away
                + rect("SHALLOW", 136.4412) // 0.022 mm over, less than 0.005 mm more the margin
                + rect("DEEP", 136.4282) // 0.035 mm over
                // a square of 0.03 mm under the copper, too small to be crossed by 0.025 mm
                + footprint("TINY", 136.37, 101.9, 136.4, 101.93)
                + ")",
            "edges.kicad_pcb");

    List<KiCadRuleCondition.Courtyard> touched =
        new KiCadCourtyardContacts(board, courtyards).of(traceAt(board, UNDER_U7));

    assertEquals(
        List.of(
            new KiCadRuleCondition.Courtyard("NEAR", "Lib:FP", Tri.UNKNOWN, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("SHALLOW", "Lib:FP", Tri.UNKNOWN, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("DEEP", "Lib:FP", Tri.TRUE, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("TINY", "Lib:FP", Tri.UNKNOWN, Tri.FALSE)),
        touched);
  }

  @Test
  void theBandOfARoundCourtyardWidensByTheSagittaOfItsSegments() throws IOException {
    BasicBoard board = loadBoard();
    // a 10 mm circle whose corners lie at multiples of 10 degrees, so that its segments fall short
    // of it by up to 0.038 mm; the end of the track under U7 (0.0762 mm half width, its centre at
    // 136.387, 101.51 mm) lies at 175 degrees, 0.015 mm over the circle and 0.023 mm clear of the
    // segment there
    double distance = 10.0 + 0.0762 - 0.015;
    double angle = Math.toRadians(175.0);
    double x = 136.387 - distance * Math.cos(angle);
    double y = 101.51 - distance * Math.sin(angle);
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + " (footprint \"Lib:FP\" (layer \"F.Cu\") (at 0 0)\n"
                + "  (property \"Reference\" \"ROUND\" (at 0 0) (layer \"F.SilkS\"))\n"
                + String.format(
                    Locale.ROOT,
                    "  (fp_circle (center %.6f %.6f) (end %.6f %.6f)",
                    x,
                    y,
                    x + 10.0,
                    y)
                + " (stroke (width 0.05) (type solid)) (fill no) (layer \"F.CrtYd\")))\n"
                + ")",
            "round.kicad_pcb");

    assertEquals(
        List.of(new KiCadRuleCondition.Courtyard("ROUND", "Lib:FP", Tri.UNKNOWN, Tri.FALSE)),
        new KiCadCourtyardContacts(board, courtyards).of(traceAt(board, UNDER_U7)));
  }

  @Test
  void aCourtyardThatCannotBeUsedIsUnknownForEveryItem() throws IOException {
    BasicBoard board = loadBoard();
    BasicBoard original = loadBoard();
    int design = value(original, traceAt(original, FAR_FROM_U7), pin(original, "J25", "1"));
    // three sides of a square, 1 mm from U7 and 30 mm from the track on the bottom
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + " (footprint \"Lib:FP\" (layer \"F.Cu\") (at 0 0)\n"
                + "  (property \"Reference\" \"OPEN\" (at 0 0) (layer \"F.SilkS\"))\n"
                + "  (fp_line (start 143 97) (end 144 97)"
                + " (stroke (width 0.05) (type solid)) (layer \"F.CrtYd\"))\n"
                + "  (fp_line (start 144 97) (end 144 98)"
                + " (stroke (width 0.05) (type solid)) (layer \"F.CrtYd\"))\n"
                + "  (fp_line (start 144 98) (end 143 98)"
                + " (stroke (width 0.05) (type solid)) (layer \"F.CrtYd\")))\n"
                + ")",
            "open.kicad_pcb");

    assertEquals(
        List.of(new KiCadRuleCondition.Courtyard("OPEN", "Lib:FP", Tri.UNKNOWN, Tri.FALSE)),
        new KiCadCourtyardContacts(board, courtyards).of(traceAt(board, FAR_FROM_U7)));
    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            board,
            rules(
                "(rule \"near_open\" (condition \"A.intersectsCourtyard('OPEN')\")"
                    + " (constraint clearance (min 0.5mm)))"),
            courtyards);
    Pin far = pin(board, "J25", "1");
    assertEquals(mm(board, 0.5), value(board, traceAt(board, FAR_FROM_U7), far));
    assertNotEquals(mm(board, 0.5), design);
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.startsWith("open.kicad_pcb: the courtyards of OPEN do not close")),
        result.warnings().toString());
  }

  @Test
  void aPadWhoseLayersDisagreeHasAnUnknownContact() throws IOException {
    // J25's round pad, 2 mm on Top, made 1 mm on Bottom, at x = 188.595 mm
    BasicBoard board =
        loadBoard(
            dsn -> dsn.replace("(shape (circle Bottom 1998.98))", "(shape (circle Bottom 1000))"));
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + footprint("X1", 189.295, 117.3, 190.0, 118.1)
                + ")",
            "pad.kicad_pcb");

    // Top reaches 0.3 mm into the courtyard, Bottom stays 0.2 mm away
    assertEquals(
        List.of(new KiCadRuleCondition.Courtyard("X1", "Lib:FP", Tri.UNKNOWN, Tri.FALSE)),
        new KiCadCourtyardContacts(board, courtyards).of(pin(board, "J25", "1")));
  }

  @Test
  void anOvalPadIsTestedByItsShapeAndNotByTheOctagonThatBoundsIt() throws IOException {
    String bm08 = "Issue508-DAC2020_bm08.dsn";
    BasicBoard board;
    try (InputStream input = Files.newInputStream(TestFixtures.resolvePath(bm08))) {
      board = ((BoardReadResult.Success) DsnReader.readBoard(input, null, null, bm08)).board();
    }
    // U8's oval pads, 3.048 by 1.524 mm: the octagon reaches 8 % of 0.762 mm past each end at
    // 22.5 degrees, where a courtyard 0.038 mm from the oval begins
    Pin pad = pin(board, "U8", "1");
    PadOval oval = pad.getPlacedOval(0);
    assertNotNull(oval);
    assertEquals(oval.start().y, oval.end().y, 1e-6);
    FloatPoint end = oval.start().x > oval.end().x ? oval.start() : oval.end();
    double angle = Math.toRadians(22.5);
    double reach = oval.radius() + board.communication.physicalToBoard(38, Unit.UM);
    double size = board.communication.physicalToBoard(1000, Unit.UM);
    FloatPoint near =
        new FloatPoint(end.x + reach * Math.cos(angle), end.y + reach * Math.sin(angle));
    double[] a = board.communication.coordinateTransform.boardToDsn(near);
    double[] b =
        board.communication.coordinateTransform.boardToDsn(
            new FloatPoint(near.x + size, near.y + size));
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + footprint("X1", a[0] / 1000, -b[1] / 1000, b[0] / 1000, -a[1] / 1000)
                + ")",
            "oval.kicad_pcb");

    assertEquals(List.of(), new KiCadCourtyardContacts(board, courtyards).of(pad));
  }

  @Test
  void aCustomPadThatIsOneConvexPolygonTouchesACourtyardOnlyWhereACornerDoes() throws IOException {
    // U9's pin 3 as a custom pad of the same outline, at 172.9, 102.61 mm, from x = 171.95 to
    // 173.85 mm and y = 102.21 to 103.01 mm: KiCad's convex hull of a custom pad may cover a
    // courtyard that its copper misses
    BasicBoard board =
        loadBoard(
            dsn ->
                customPads(
                    dsn, "(polygon Top 0  -950 -400  950 -400  950 400  -950 400  -950 -400)"));
    Pin pad = pin(board, "U9", "3");

    assertEquals(
        List.of(
            new KiCadRuleCondition.Courtyard("EDGE", "Lib:FP", Tri.UNKNOWN, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("CORNER", "Lib:FP", Tri.TRUE, Tri.FALSE)),
        new KiCadCourtyardContacts(board, edgeAndCorner()).of(pad));
  }

  @Test
  void aPadOfAnyOtherShapeIsTestedByItsShape() throws IOException {
    // U9's pin 3 is a rectangle, which KiCad exports as it is
    BasicBoard board = loadBoard();
    Pin pad = pin(board, "U9", "3");

    assertEquals(
        List.of(
            new KiCadRuleCondition.Courtyard("EDGE", "Lib:FP", Tri.TRUE, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("CORNER", "Lib:FP", Tri.TRUE, Tri.FALSE)),
        new KiCadCourtyardContacts(board, edgeAndCorner()).of(pad));
  }

  @Test
  void aCustomPadThatIsNotConvexIsTestedWhole() throws IOException {
    // U9's pads made an L, its arm a piece of copper apart from the pin: pin 3, at 172.9, 102.61 mm
    // and turned by 180 degrees, has its arm from x = 171.95 to 172.35 mm, y = 103.01 to 105.01 mm
    BasicBoard board =
        loadBoard(
            dsn ->
                customPads(
                    dsn,
                    "(polygon Top 0  -950 -400  950 -400  950 2400  550 2400  550 400"
                        + "  -950 400  -950 -400)"));
    Pin pad = pin(board, "U9", "3");
    assertTrue(pad.getPadstack().hasAuxiliaryShapes());
    KiCadCourtyards courtyards =
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                // a courtyard of 0.2 mm square, 0.05 mm inside the far end of the arm, 1.75 mm
                // from the rest
                + footprint("X1", 172.0, 104.76, 172.2, 104.96)
                // across the middle of the edge of the pin, away from its corners: a polygon that
                // is not convex is not a hull, so this is copper
                + footprint("EDGE", 172.7, 102.5, 173.1, 103.5)
                + ")",
            "custom.kicad_pcb");

    assertEquals(
        List.of(
            new KiCadRuleCondition.Courtyard("X1", "Lib:FP", Tri.TRUE, Tri.FALSE),
            new KiCadRuleCondition.Courtyard("EDGE", "Lib:FP", Tri.TRUE, Tri.FALSE)),
        new KiCadCourtyardContacts(board, courtyards).of(pad));
  }

  @Test
  void aPlaneIsTestedAgainstTheCourtyards() throws IOException {
    // the GND planes of this board cover it whole
    String cnh = "Issue230-CNH_Functional_Tester/CNH_Functional_Tester_1.dsn";
    BasicBoard board;
    try (InputStream input = Files.newInputStream(TestFixtures.resolvePath(cnh))) {
      board = ((BoardReadResult.Success) DsnReader.readBoard(input, null, null, cnh)).board();
    }
    Item plane = null;
    Item pin = null;
    for (Item item : board.getItems()) {
      if (item instanceof ConductionArea && plane == null) {
        plane = item;
      } else if (item instanceof Pin && pin == null) {
        pin = item;
      }
    }
    assertNotNull(plane);
    assertNotNull(pin);

    KiCadDesignRulesTranslator.apply(
        board,
        rules(
            "(rule \"plane_at_x1\" (condition \"A.Type == 'Zone' && A.intersectsCourtyard('X1')\")"
                + " (constraint clearance (min 0.05mm)))"),
        KiCadCourtyards.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + footprint("X1", 149, 119, 151, 121)
                + ")",
            "plane.kicad_pcb"));

    assertEquals(mm(board, 0.05), value(board, plane, pin));
  }

  @Test
  void withoutTheCourtyardsTheRuleAppliesWhereverItMayMatch() throws IOException {
    BasicBoard board = loadBoard();

    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            board,
            rules(
                "(rule \"near_u7\" (condition \"A.intersectsCourtyard('U7')\")"
                    + " (constraint clearance (min 0.5mm)))"));

    assertEquals(mm(board, 0.5), value(board, traceAt(board, FAR_FROM_U7), pin(board, "J25", "1")));
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                w ->
                    w.startsWith(
                        "rule 'near_u7': the courtyards are not known without the KiCad"
                            + " board (.kicad_pcb)")),
        result.warnings().toString());
  }

  /** A footprint with a rectangular front courtyard from x to 137.5 mm, y 101.6 to 102.2 mm. */
  private static String rect(String reference, double x) {
    return footprint(reference, x, 101.6, 137.5, 102.2);
  }

  /** A footprint with a rectangular front courtyard, corners in millimetres. */
  private static String footprint(String reference, double x1, double y1, double x2, double y2) {
    return " (footprint \"Lib:FP\" (layer \"F.Cu\") (at 0 0)\n"
        + "  (property \"Reference\" \""
        + reference
        + "\" (at 0 0) (layer \"F.SilkS\"))\n"
        + "  (fp_rect (start "
        + x1
        + " "
        + y1
        + ") (end "
        + x2
        + " "
        + y2
        + ") (stroke (width 0.05) (type solid)) (fill no) (layer \"F.CrtYd\")))\n";
  }

  /** Courtyards across the middle of the long edge of U9's pin 3 and over one of its corners. */
  private static KiCadCourtyards edgeAndCorner() {
    return KiCadCourtyards.parse(
        "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
            // across the middle of an edge, 0.51 mm into the pad
            + footprint("EDGE", 172.7, 102.5, 173.1, 103.5)
            // over the corner at 173.85, 103.01 mm
            + footprint("CORNER", 173.6, 102.8, 174.1, 103.3)
            + ")",
        "corners.kicad_pcb");
  }

  /** U9's pads with this shape, their padstack named as KiCad names that of a custom pad. */
  private static String customPads(String dsn, String polygon) {
    return dsn.replace("Rect[T]Pad_1900x800_um", "Cust[T]Pad_1900.000000x800.000000")
        .replace("(shape (rect Top -950 -400 950 400))", "(shape " + polygon + ")");
  }

  /** Each pin of a footprint on the bottom touches its front courtyard, and not its back one. */
  private static void assertPinsTouchTheFrontCourtyard(
      String fixture, String reference, String libraryId, int pinCount) throws IOException {
    String dsn = fixture + ".dsn";
    BasicBoard board;
    try (InputStream input = Files.newInputStream(TestFixtures.resolvePath(dsn))) {
      board = ((BoardReadResult.Success) DsnReader.readBoard(input, null, null, dsn)).board();
    }
    KiCadCourtyardContacts contacts =
        new KiCadCourtyardContacts(
            board, KiCadCourtyards.read(TestFixtures.resolvePath(fixture + ".kicad_pcb")));
    KiCadRuleCondition.Courtyard front =
        new KiCadRuleCondition.Courtyard(reference, libraryId, Tri.TRUE, Tri.FALSE);
    int pins = 0;
    for (Item item : board.getItems()) {
      if (item instanceof Pin pin) {
        Component component = board.components.get(pin.getComponentId());
        if (reference.equals(component.name)) {
          assertFalse(component.placedOnFront());
          List<KiCadRuleCondition.Courtyard> touched = contacts.of(pin);
          assertTrue(touched.contains(front), reference + "-" + pin.name() + ": " + touched);
          pins++;
        }
      }
    }
    assertEquals(pinCount, pins);
  }

  private static KiCadDesignRules rules(String rule) {
    return KiCadDesignRules.parse("(version 1)\n" + rule + "\n", "courtyard.kicad_dru");
  }

  private static BasicBoard loadBoard() throws IOException {
    return loadBoard(dsn -> dsn);
  }

  private static BasicBoard loadBoard(UnaryOperator<String> edit) throws IOException {
    String dsn = Files.readString(TestFixtures.resolvePath(DSN), StandardCharsets.UTF_8);
    InputStream input = new ByteArrayInputStream(edit.apply(dsn).getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(input, null, null, DSN);
    assertTrue(result instanceof BoardReadResult.Success, "fixture must load");
    return ((BoardReadResult.Success) result).board();
  }

  /** The trace with a corner at this point of the design (DSN units). */
  private static PolylineTrace traceAt(BasicBoard board, double[] dsnPoint) {
    FloatPoint point = board.communication.coordinateTransform.dsnToBoard(dsnPoint);
    for (Item item : board.getItems()) {
      if (item instanceof PolylineTrace trace) {
        for (int i = 0; i < trace.polyline().cornerCount(); i++) {
          if (trace.polyline().cornerApprox(i).distance(point) < 1) {
            return trace;
          }
        }
      }
    }
    throw new AssertionError("no trace at " + dsnPoint[0] + " " + dsnPoint[1]);
  }

  private static Pin pin(BasicBoard board, String reference, String number) {
    for (Item item : board.getItems()) {
      if (item instanceof Pin pin
          && number.equals(pin.name())
          && reference.equals(board.components.get(pin.getComponentId()).name)) {
        return pin;
      }
    }
    throw new AssertionError("pin " + reference + "-" + number + " not found");
  }

  private static int mm(BasicBoard board, double value) {
    int units = (int) Math.ceil(board.communication.physicalToBoard(value * 1000.0, Unit.UM));
    return (units + 1) / 2 * 2;
  }

  private static int value(BasicBoard board, Item first, Item second) {
    return board.rules.clearanceMatrix.getValue(
        first.clearanceClassIndex(), second.clearanceClassIndex(), 0, false);
  }

  private static int traceToPinValue(BasicBoard board, String traceNet, Pin pin) {
    var net = board.rules.nets.get(traceNet, 1);
    assertNotNull(net, traceNet);
    return board.rules.clearanceMatrix.getValue(
        net.getNetClass().getTraceClearanceClass(), pin.clearanceClassIndex(), 0, false);
  }
}
