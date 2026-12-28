package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** Reading a .kicad_dru file and translating its clearance rules onto a loaded board. */
class KiCadDesignRulesTest {

  private static final String DSN = "Issue110-RelayModule.dsn";
  private static final String DRU = "Issue110-RelayModule.kicad_dru";

  @Test
  void warnsAboutNamesThatMatchNothingInTheDesign() throws IOException {
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "renamed_class" (condition "A.NetClass == 'HV'")
              (constraint clearance (min 3mm)))
            (rule "misspelt_net" (condition "A.NetName != 'GDN' && B.NetClass == 'HighVoltage'")
              (constraint clearance (min 3mm)))
            (rule "no_such_footprint"
              (condition "A.memberOfFootprint('K9') || A.hasNetclass('Mains')")
              (constraint clearance (min 3mm)))
            (rule "all_exist"
              (condition "A.NetClass == 'Default' && A.NetName == 'Net-(FU1-*' && 'GND' == B.NetName && A.memberOfFootprint('K*') && B.hasNetclass('HighVoltage')")
              (constraint clearance (min 3mm)))
            """,
            "names.kicad_dru");
    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(loadBoard(), rules);

    List<String> noMatch =
        result.warnings().stream().filter(w -> w.contains("matches no net class")).toList();
    assertEquals(
        List.of(
            "rule 'renamed_class': 'A.NetClass == 'HV''",
            "rule 'misspelt_net': 'A.NetName != 'GDN''",
            "rule 'no_such_footprint': 'A.memberOfFootprint('K9')'",
            "rule 'no_such_footprint': 'A.hasNetclass('Mains')'"),
        noMatch.stream().map(w -> w.substring(0, w.indexOf(" matches no net class"))).toList());
  }

  @Test
  void noNameWarningWhenEveryNameExists() throws IOException {
    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            loadBoard(), KiCadDesignRules.read(TestFixtures.resolvePath(DRU)));
    assertTrue(
        result.warnings().stream().noneMatch(w -> w.contains("matches no net class")),
        result.warnings().toString());
  }

  @Test
  void readsRulesConstraintsAndUnits() {
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            # a comment
            (rule "a" (layer outer) (condition "A.NetClass == 'HV'")
              (constraint clearance (min 0.5mm)) (constraint track_width (min 10mil)))
            (rule b (constraint clearance (min 20mil)) (severity ignore))
            (rule "c" (constraint clearance (min 0.3)) (constraint creepage (min 1in)))
            """,
            "test.kicad_dru");
    List<KiCadDesignRules.Rule> list = rules.rules();
    assertEquals(3, list.size());
    assertEquals("outer", list.get(0).layer());
    assertEquals(500.0, list.get(0).clearanceUm(), 1e-9);
    assertEquals(List.of("track_width 0.2540 mm"), list.get(0).otherConstraints());
    assertEquals(508.0, list.get(1).clearanceUm(), 1e-9);
    assertTrue(list.get(1).ignored());
    assertNull(list.get(1).condition());
    // a value without unit is read as millimetres, which is never less strict than KiCad
    assertEquals(300.0, list.get(2).clearanceUm(), 1e-9);
    assertEquals(25400.0, list.get(2).creepageUm(), 1e-9);
    assertTrue(list.get(2).warnings().getFirst().contains("no unit"));
    assertEquals(List.of(), list.get(2).otherConstraints());
  }

  @Test
  void readsTheMaximumOfAViaCount() {
    List<KiCadDesignRules.Rule> list =
        KiCadDesignRules.parse(
                """
                (version 1)
                (rule "rf" (condition "A.NetName == '/OSC_IN'") (constraint via_count (max 0)))
                (rule "range" (constraint via_count (min 1) (max 2)))
                (rule "no_max" (constraint via_count (min 1)))
                (rule "not_a_number" (constraint via_count (max two)))
                """,
                "test.kicad_dru")
            .rules();
    assertEquals(0, list.get(0).maxVias());
    assertEquals(List.of(), list.get(0).otherConstraints());
    assertEquals(2, list.get(1).maxVias());
    assertNull(list.get(2).maxVias());
    assertEquals(List.of("via_count"), list.get(2).otherConstraints());
    assertNull(list.get(3).maxVias());
    assertTrue(list.get(3).warnings().getFirst().contains("maximum 'two'"));
  }

  @Test
  void viaCountOfZeroTakesTheViasOfItsNets() throws IOException {
    BasicBoard board = loadBoard();
    NetClass original = net(board, "GND").getNetClass();
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "oscillator"
                  (condition "A.NetName == '/OSC_IN' || A.NetName == '/OSC_OUT'")
                  (constraint via_count (max 0)))
                """,
                "test.kicad_dru"));

    String noVia = original.getName() + "_no_via";
    assertEquals(List.of(noVia), result.netClassesWithoutVias());
    for (String name : List.of("/OSC_IN", "/OSC_OUT")) {
      NetClass netClass = net(board, name).getNetClass();
      assertEquals(noVia, netClass.getName());
      assertEquals(0, netClass.getViaRule().viaCount(), name + " must have no via");
      assertTrue(netClass.areViasForbidden(), name + " must not fall back to the board vias");
      assertEquals(original.getTraceHalfWidth(0), netClass.getTraceHalfWidth(0));
      assertEquals(original.getTraceClearanceClass(), netClass.getTraceClearanceClass());
    }
    // the other nets of the class keep their vias
    assertEquals(original, net(board, "GND").getNetClass());
    assertTrue(original.getViaRule().viaCount() > 0);
    assertFalse(original.areViasForbidden());
    assertTrue(net(board, "Net-(FU1-Pad1)").getNetClass().getViaRule().viaCount() > 0);
    assertTrue(
        KiCadDesignRulesTranslator.summary(result, "test.kicad_dru")
            .contains("no via in net class(es) [" + noVia + "]"));
  }

  @Test
  void viaCountOfZeroForAWholeNetClassChangesTheClass() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "mains_on_one_layer" (condition "A.NetClass == 'HighVoltage'")
              (constraint via_count (max 0)))
            """,
            "test.kicad_dru");

    assertEquals(
        List.of("HighVoltage"),
        KiCadDesignRulesTranslator.apply(board, rules).netClassesWithoutVias());
    assertEquals(0, net(board, "Net-(K1-Pad2)").getNetClass().getViaRule().viaCount());
    assertNull(board.rules.netClasses.get("HighVoltage_no_via"));
    assertTrue(net(board, "GND").getNetClass().getViaRule().viaCount() > 0);
  }

  @Test
  void laterViaCountRuleOverridesAZero() throws IOException {
    BasicBoard board = loadBoard();
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "one_layer" (constraint via_count (max 0)))
                (rule "ground" (condition "A.NetName == 'GND'") (constraint via_count (max 2)))
                (rule "supply" (condition "A.NetName == '+3V3'") (constraint via_count (max 0))
                  (severity ignore))
                """,
                "test.kicad_dru"));

    assertEquals(0, net(board, "/OSC_IN").getNetClass().getViaRule().viaCount());
    assertEquals(0, net(board, "Net-(K1-Pad2)").getNetClass().getViaRule().viaCount());
    assertTrue(net(board, "GND").getNetClass().getViaRule().viaCount() > 0);
    assertTrue(net(board, "+3V3").getNetClass().getViaRule().viaCount() > 0);
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("rule 'ground': constraint via_count max 2 not translated")),
        result.warnings().toString());
    // the vias the design already has on the nets that lose theirs are kept, and reported
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("net '/KN1' may have no via") && w.contains("kept")),
        result.warnings().toString());
  }

  @Test
  void viaCountConditionNamesTheNetClassesOfTheDesign() throws IOException {
    BasicBoard board = loadBoard();
    // the clearance rule splits HighVoltage; the via count still applies to all its nets
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "fuse_1_poles"
                  (condition "A.NetName == 'Net-(FU1-*' && B.NetName == 'Net-(FU1-*'")
                  (constraint clearance (min 2.5mm)))
                (rule "mains_on_one_layer" (condition "A.NetClass == 'HighVoltage'")
                  (constraint via_count (max 0)))
                """,
                "test.kicad_dru"));

    assertTrue(result.splitNetClasses().containsKey("HighVoltage"), result.toString());
    for (String name :
        List.of(
            "Net-(FU1-Pad1)",
            "Net-(FU1-Pad2)",
            "Net-(FU2-Pad1)",
            "Net-(FU2-Pad2)",
            "Net-(K1-Pad2)",
            "Net-(K2-Pad2)")) {
      assertEquals(0, net(board, name).getNetClass().getViaRule().viaCount(), name);
    }
    assertTrue(net(board, "GND").getNetClass().getViaRule().viaCount() > 0);
  }

  @Test
  void viaCountConditionThatCannotBeEvaluatedTakesTheViasWhereItMayMatch() throws IOException {
    BasicBoard board = loadBoard();
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "rf_in_the_zone"
                  (condition "A.NetName == '/OSC_IN' && A.intersectsArea('rf_zone')")
                  (constraint via_count (max 0)))
                (rule "typo" (condition "A.NetName == '/NO_SUCH_NET'")
                  (constraint via_count (max 0)))
                """,
                "test.kicad_dru"));

    assertEquals(0, net(board, "/OSC_IN").getNetClass().getViaRule().viaCount());
    assertTrue(net(board, "/OSC_OUT").getNetClass().getViaRule().viaCount() > 0);
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                w -> w.contains("rule 'rf_in_the_zone'") && w.contains("cannot be evaluated")),
        result.warnings().toString());
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("rule 'typo': constraint via_count matches no net")),
        result.warnings().toString());
  }

  @Test
  void translatesCreepageConstraintsAsRoutingClearance() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "mains_creepage_only"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint creepage (min 5mm)))
            """,
            "creepage.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);

    assertEquals(1, result.translatedRules());
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("creepage") && w.contains("applied conservatively")));
    // the creepage applies to the copper the router adds
    assertEquals(mm(board, 5.0), traceValue(board, "Net-(K2-Pad2)", "Net-(K1-Pad1)"));
    assertEquals(mm(board, 5.0), traceToPinValue(board, "Net-(K1-Pad1)", pin(board, "K2", "2")));
  }

  @Test
  void leavesTheCreepageBetweenTwoPadsToKiCad() throws IOException {
    BasicBoard original = loadBoard();
    int designValue =
        value(original.rules.clearanceMatrix, pin(original, "K1", "1"), pin(original, "K2", "2"));
    BasicBoard board = loadBoard();
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "mains_creepage_only"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint creepage (min 5mm)))
            """,
            "creepage.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);

    // the router never moves a pad, and a slot between two pads (not modelled) may lengthen their
    // creepage path: between pads, the clearance of the design stays, and KiCad checks the creepage
    assertEquals(
        designValue,
        value(board.rules.clearanceMatrix, pin(board, "K1", "1"), pin(board, "K2", "2")));
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                w ->
                    w.contains("'mains_creepage_only'")
                        && w.contains("creepage not applied between two pads")));
  }

  @Test
  void laterClearanceRuleDoesNotLowerAnEarlierCreepage() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "mains_creepage"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint creepage (min 5mm)))
            (rule "low_voltage_clearance"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint clearance (min 0.3mm)))
            """,
            "creepage-then-clearance.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);

    // KiCad keeps one rule list per constraint type: the clearance rule does not override the
    // creepage, which still asks for 5 mm from the copper the router adds
    assertEquals(2, result.translatedRules());
    assertEquals(mm(board, 5.0), traceValue(board, "Net-(K2-Pad2)", "Net-(K1-Pad1)"));
    assertEquals(mm(board, 5.0), traceToPinValue(board, "Net-(K1-Pad1)", pin(board, "K2", "2")));
    // between two pads, only the clearance rule counts
    assertEquals(
        mm(board, 0.3),
        value(board.rules.clearanceMatrix, pin(board, "K1", "1"), pin(board, "K2", "2")));
  }

  @Test
  void lastMatchingCreepageRuleSetsTheCreepage() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "mains"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint clearance (min 4mm))
              (constraint creepage (min 6mm)))
            (rule "mains_creepage_relaxed"
              (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
              (constraint creepage (min 1mm)))
            """,
            "creepage-relaxed.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);

    // the later creepage rule sets the creepage (1 mm), the clearance of the first rule stays
    assertEquals(2, result.translatedRules());
    assertEquals(
        mm(board, 4.0),
        value(board.rules.clearanceMatrix, pin(board, "K1", "1"), pin(board, "K2", "2")));
  }

  @Test
  void resetsReducedSmdToSmdClearanceWhenDruApplied() throws IOException {
    BasicBoard board = loadBoard();
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    int defaultClass = matrix.getNo("default");
    int smdClass = matrix.getNo("smd");
    if (smdClass <= 0) {
      matrix.appendClass("smd");
      smdClass = matrix.getNo("smd");
    }
    int defaultVal = matrix.getValue(defaultClass, defaultClass, 0, false);
    matrix.setValue(smdClass, smdClass, 0, Math.max(1, defaultVal / 4));

    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "hv"
              (condition "A.NetClass == 'HighVoltage'")
              (constraint clearance (min 3mm)))
            """,
            "smd.kicad_dru");

    KiCadDesignRulesTranslator.apply(board, rules);

    assertEquals(defaultVal, matrix.getValue(smdClass, smdClass, 0, false));
  }

  @Test
  void translatesClearanceRulesOntoTheBoard() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            board, KiCadDesignRules.read(TestFixtures.resolvePath(DRU)));

    assertEquals(4, result.translatedRules());
    assertTrue(result.addedClearanceClasses() > 0);
    // the nets of FU1 need their own class: 1.5 mm between them, 2 mm or more to the others
    assertEquals(
        List.of("HighVoltage", "HighVoltage_2"), result.splitNetClasses().get("HighVoltage"));
    assertTrue(result.warnings().stream().anyMatch(w -> w.contains("creepage")));
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("intersectsArea") && w.contains("may")));

    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    // the last matching rule wins: coil to contacts of the same relay (2.5 mm), then mains
    // isolation; the coil rule sets only a clearance, and between two pads the creepage of the
    // mains isolation (3 mm) is left to KiCad
    assertEquals(mm(board, 2.5), value(matrix, pin(board, "K1", "1"), pin(board, "K1", "2")));
    assertEquals(mm(board, 3.0), value(matrix, pin(board, "K1", "1"), pin(board, "K2", "2")));
    // a rule may lower the clearance of the net class (2 mm)
    assertEquals(mm(board, 1.5), traceValue(board, "Net-(FU1-Pad1)", "Net-(FU1-Pad2)"));
    // where a rule that cannot be evaluated may match and no later rule surely does, its value
    // is taken: never less strict than KiCad
    assertEquals(mm(board, 4.0), traceValue(board, "Net-(FU1-Pad1)", "Net-(FU2-Pad1)"));
    assertEquals(mm(board, 3.0), traceValue(board, "Net-(FU2-Pad1)", "GND"));
    // pairs without a matching rule keep the clearance of the design
    BasicBoard original = loadBoard();
    assertEquals(traceValue(original, "GND", "+5V"), traceValue(board, "GND", "+5V"));
  }

  @Test
  void libraryIdentifierIsTheImageNameWithoutTheVariantSuffix() throws IOException {
    BasicBoard board = loadBoard();
    // K2 is placed with the image "Реле:SRD-xxVDC-SL-C::1", a variant of K1's footprint
    assertEquals("Реле:SRD-xxVDC-SL-C", libraryId(board, "K1"));
    assertEquals("Реле:SRD-xxVDC-SL-C", libraryId(board, "K2"));
    assertEquals("Diode_THT:D_DO-41_SOD81_P7.62mm_Horizontal", libraryId(board, "VD4"));
  }

  @Test
  void footprintSelectorWithLibraryIdentifierSetsTheClearance() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "around_relays"
              (condition "A.memberOfFootprint('Реле:SRD-*') && !B.memberOfFootprint('Реле:*')")
              (constraint clearance (min 7mm)))
            """,
            "test.kicad_dru"));
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    // both relays, K2 through its variant image, keep 7 mm to the other footprints
    assertEquals(mm(board, 7.0), value(matrix, pin(board, "K1", "1"), pin(board, "VD4", "1")));
    assertEquals(mm(board, 7.0), value(matrix, pin(board, "K2", "1"), pin(board, "VD4", "1")));
  }

  @Test
  void footprintSelectorIsCaseSensitive() throws IOException {
    BasicBoard board = loadBoard();
    KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "around_k1_lower"
              (condition "A.memberOfFootprint('k1') && !B.memberOfFootprint('k1')")
              (constraint clearance (min 9mm)))
            (rule "around_k2"
              (condition "A.memberOfFootprint('K2') && !B.memberOfFootprint('K2')")
              (constraint clearance (min 7mm)))
            """,
            "test.kicad_dru"));
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    // KiCad's wxString::Matches: 'k1' is not the reference K1, 'K2' is K2
    assertNotEquals(mm(board, 9.0), value(matrix, pin(board, "K1", "1"), pin(board, "VD4", "1")));
    assertEquals(mm(board, 7.0), value(matrix, pin(board, "K2", "1"), pin(board, "VD4", "1")));
  }

  @Test
  void footprintPossiblyRenamedByTheExportGetsTheRuleAndAWarning() throws IOException {
    // A board with two footprints K1: the KiCad export names the second one K1_1
    BasicBoard board =
        loadBoard(
            dsn -> dsn.replace("(place K2 ", "(place K1_1 ").replaceAll("(?<=[ (])K2-", "K1_1-"));
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "around_k1"
                  (condition "A.memberOfFootprint('K1') && !B.memberOfFootprint('K1')")
                  (constraint clearance (min 7mm)))
                """,
                "test.kicad_dru"));
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    assertEquals(mm(board, 7.0), value(matrix, pin(board, "K1", "1"), pin(board, "VD4", "1")));
    // K1_1 may be the second K1: the rule may apply, so it does (never less strict than KiCad)
    assertEquals(mm(board, 7.0), value(matrix, pin(board, "K1_1", "1"), pin(board, "VD4", "1")));
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("K1_1") && w.contains("may be duplicate references")),
        result.warnings().toString());
    // The warning on KiCad-renamed duplicates is still given
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("'K1_1' appears to be a KiCad-renamed duplicate of 'K1'")),
        result.warnings().toString());
  }

  /** K1 with a plated pad without net, which the KiCad export writes as a round keepout. */
  private static BasicBoard loadBoardWithPadKeepout() throws IOException {
    return loadBoard(
        dsn ->
            dsn.replace(
                "(image \"Реле:SRD-xxVDC-SL-C\"\n",
                "(image \"Реле:SRD-xxVDC-SL-C\"\n"
                    + "      (keepout \"\" (circle F.Cu 1500 -6000 -6000))\n"
                    + "      (keepout \"\" (circle B.Cu 1500 -6000 -6000))\n"));
  }

  private static ObstacleArea padKeepout(BasicBoard board, String reference) {
    for (Item item : board.getItems()) {
      if (item.getClass() == ObstacleArea.class
          && item.getComponentId() > 0
          && ((ObstacleArea) item).getRelativeArea() instanceof Circle
          && reference.equals(board.components.get(item.getComponentId()).name)) {
        return (ObstacleArea) item;
      }
    }
    throw new AssertionError("no keepout in " + reference);
  }

  @Test
  void padWithoutNetExportedAsKeepoutGetsTheRulesOfItsFootprint() throws IOException {
    BasicBoard board = loadBoardWithPadKeepout();
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "around_k1"
                  (condition "A.memberOfFootprint('K1') && !B.memberOfFootprint('K1')")
                  (constraint clearance (min 7mm)))
                """,
                "test.kicad_dru"));
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    // KiCad applies the rule to the pad: Freerouting to the keepout it was exported as
    assertEquals(mm(board, 7.0), value(matrix, padKeepout(board, "K1"), pin(board, "VD4", "1")));
    assertEquals(
        mm(board, 7.0),
        matrix.getValue(
            padKeepout(board, "K1").clearanceClassIndex(),
            board.rules.nets.get("GND", 1).getNetClass().getTraceClearanceClass(),
            0,
            false));
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("pads without net exported as keepouts in K1")),
        result.warnings().toString());
    // Circular netless pad keepouts are now handled, so the unsupported-keepout warning is omitted
    assertFalse(
        result.warnings().stream()
            .anyMatch(w -> w.contains("unsupported footprint image keepout(s)")),
        result.warnings().toString());
  }

  @Test
  void padWithoutNetExportedAsKeepoutIsAPadWithoutNet() throws IOException {
    BasicBoard board = loadBoardWithPadKeepout();
    KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "gnd_wide"
              (condition "A.NetName == 'GND' && B.NetName != 'GND' && B.Type == 'Pad'")
              (constraint clearance (min 3mm)))
            """,
            "test.kicad_dru"));
    // The Own-Mailbox case: a GND trace at 3 mm from the pad without net
    assertEquals(
        mm(board, 3.0),
        board.rules.clearanceMatrix.getValue(
            padKeepout(board, "K1").clearanceClassIndex(),
            board.rules.nets.get("GND", 1).getNetClass().getTraceClearanceClass(),
            0,
            false));
  }

  @Test
  void leavesCreepageBetweenPadAndPadKeepoutToKiCad() throws IOException {
    BasicBoard board = loadBoardWithPadKeepout();
    ObstacleArea padKeepout = padKeepout(board, "K1");
    Pin hvPin = pin(board, "K2", "2");
    int designValue = value(board.rules.clearanceMatrix, padKeepout, hvPin);

    KiCadDesignRulesTranslator.Result result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "mains_creepage_pad_keepout"
                  (condition "A.NetClass == 'HighVoltage' && B.NetClass != 'HighVoltage'")
                  (constraint creepage (min 5mm)))
                """,
                "creepage-pad-keepout.kicad_dru"));

    // A netless pad exported as a keepout counts as a pad for the pad-to-pad creepage exception
    assertEquals(designValue, value(board.rules.clearanceMatrix, padKeepout, hvPin));
    // Copper added by the router still observes the 5 mm creepage against the netless pad keepout
    assertEquals(
        mm(board, 5.0),
        board.rules.clearanceMatrix.getValue(
            padKeepout.clearanceClassIndex(),
            board.rules.nets.get("Net-(K2-Pad2)", 1).getNetClass().getTraceClearanceClass(),
            0,
            false));
    assertTrue(
        result.warnings().stream()
            .anyMatch(
                w ->
                    w.contains("'mains_creepage_pad_keepout'")
                        && w.contains("creepage not applied between two pads")));
  }

  @Test
  void numberAndPlatingOfAPadExportedAsKeepoutAreUnknown() throws IOException {
    BasicBoard board = loadBoardWithPadKeepout();
    KiCadDesignRulesTranslator.apply(
        board,
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "pad_9"
              (condition "A.Pad_Number == '9' && B.Type == 'Pad'")
              (constraint clearance (min 5mm)))
            (rule "npth"
              (condition "!A.isPlated() && A.Type == 'Pad' && B.Type == 'Pad'")
              (constraint clearance (min 6mm)))
            """,
            "test.kicad_dru"));
    // K1 has no pad 9, but the pad exported as a keepout may be one, and may be unplated: the
    // largest clearance that may apply applies
    assertEquals(
        mm(board, 6.0),
        value(board.rules.clearanceMatrix, padKeepout(board, "K1"), pin(board, "VD4", "1")));
    // the pins of K1 are known: neither rule applies to them
    assertNotEquals(
        mm(board, 5.0),
        value(board.rules.clearanceMatrix, pin(board, "K1", "1"), pin(board, "VD4", "1")));
  }

  @Test
  void otherKeepoutsKeepTheirClearance() throws IOException {
    // a polygonal keepout of K1 (a rule area of the footprint) and a round keepout of the board
    BasicBoard board =
        loadBoard(
            dsn ->
                dsn.replace(
                        "(image \"Реле:SRD-xxVDC-SL-C\"\n",
                        "(image \"Реле:SRD-xxVDC-SL-C\"\n"
                            + "      (keepout \"\" (polygon F.Cu 0  -7000 -5000  -5000 -5000"
                            + "  -5000 -7000  -7000 -7000  -7000 -5000))\n")
                    .replaceFirst(
                        "\\(keepout \"\" \\(polygon signal 0",
                        "(keepout \"\" (circle F.Cu 1500 140000 -200000))\n    $0"));
    List<ObstacleArea> others = new ArrayList<>();
    for (Item item : board.getItems()) {
      if (item.getClass() == ObstacleArea.class
          && ((item.getComponentId() > 0)
              != (((ObstacleArea) item).getRelativeArea() instanceof Circle))) {
        others.add((ObstacleArea) item);
      }
    }
    assertTrue(others.size() >= 2, "both keepouts must load: " + others);
    int[] before = others.stream().mapToInt(Item::clearanceClassIndex).toArray();
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "around_k1"
                  (condition "A.memberOfFootprint('K1') && !B.memberOfFootprint('K1')")
                  (constraint clearance (min 7mm)))
                (rule "no_net"
                  (condition "A.Type == 'Pad' && B.Type == 'Pad'")
                  (constraint clearance (min 5mm)))
                """,
                "test.kicad_dru"));
    assertEquals(
        Arrays.toString(before),
        Arrays.toString(others.stream().mapToInt(Item::clearanceClassIndex).toArray()));
    // Polygonal footprint image keepouts are not handled as pads and still emit the warning
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("unsupported footprint image keepout(s)")),
        result.warnings().toString());
  }

  @Test
  void duplicateReferenceWarningIsCaseInsensitive() throws IOException {
    BasicBoard board =
        loadBoard(
            dsn -> dsn.replace("(place K2 ", "(place k1_1 ").replaceAll("(?<=[ (])K2-", "k1_1-"));
    var result =
        KiCadDesignRulesTranslator.apply(
            board,
            KiCadDesignRules.parse(
                """
                (version 1)
                (rule "around_k1"
                  (condition "A.memberOfFootprint('K1') && !B.memberOfFootprint('K1')")
                  (constraint clearance (min 7mm)))
                """,
                "test.kicad_dru"));
    assertTrue(
        result.warnings().stream()
            .anyMatch(w -> w.contains("'k1_1' appears to be a KiCad-renamed duplicate of 'k1'")),
        result.warnings().toString());
  }

  @Test
  void componentsRenamedByTheExport() {
    assertEquals(
        Map.of("P1_1", "P1", "p1_2", "p1"),
        KiCadDesignRulesTranslator.possiblyRenamed(
            List.of("P1", "P1_1", "p1_2", "U1_1", "R", "R_", "_1")));
  }

  private static String libraryId(BasicBoard board, String reference) {
    var component = board.components.get(reference);
    assertNotNull(component, reference);
    return KiCadDesignRulesTranslator.libraryId(component);
  }

  private static BasicBoard loadBoard() throws IOException {
    return loadBoard(dsn -> dsn);
  }

  private static BasicBoard loadBoard(UnaryOperator<String> edit) throws IOException {
    String dsn = Files.readString(TestFixtures.resolveFile(DSN).toPath(), StandardCharsets.UTF_8);
    InputStream input = new ByteArrayInputStream(edit.apply(dsn).getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(input, null, null, DSN);
    assertTrue(result instanceof BoardReadResult.Success, "fixture must load");
    return ((BoardReadResult.Success) result).board();
  }

  private static Net net(BasicBoard board, String name) {
    Net net = board.rules.nets.get(name, 1);
    assertNotNull(net, name);
    return net;
  }

  private static int mm(BasicBoard board, double value) {
    int units = (int) Math.ceil(board.communication.physicalToBoard(value * 1000.0, Unit.UM));
    return (units + 1) / 2 * 2;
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

  private static int value(ClearanceMatrix matrix, Item first, Item second) {
    return matrix.getValue(first.clearanceClassIndex(), second.clearanceClassIndex(), 0, false);
  }

  private static int traceToPinValue(BasicBoard board, String traceNet, Pin pin) {
    var net = board.rules.nets.get(traceNet, 1);
    assertNotNull(net, traceNet);
    return board.rules.clearanceMatrix.getValue(
        net.getNetClass().getTraceClearanceClass(), pin.clearanceClassIndex(), 0, false);
  }

  private static int traceValue(BasicBoard board, String firstNet, String secondNet) {
    var first = board.rules.nets.get(firstNet, 1);
    var second = board.rules.nets.get(secondNet, 1);
    assertNotNull(first, firstNet);
    assertNotNull(second, secondNet);
    return board.rules.clearanceMatrix.getValue(
        first.getNetClass().getTraceClearanceClass(),
        second.getNetClass().getTraceClearanceClass(),
        0,
        false);
  }

  @Test
  void parsesHighSpeedConstraintBounds() {
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "usb_dp"
              (condition "A.NetName == 'USB*'")
              (constraint diff_pair_gap (min 0.1mm) (opt 0.15mm) (max 0.2mm))
              (constraint diff_pair_uncoupled (max 2.5mm))
              (constraint skew (max 0.5mm)))
            (rule "ddr_len"
              (condition "A.NetName == 'DQ*'")
              (constraint length (min 20mm) (max 40mm)))
            """,
            "hs.kicad_dru");

    assertEquals(2, rules.rules().size());
    KiCadDesignRules.Rule usb = rules.rules().get(0);
    assertEquals(List.of(), usb.otherConstraints());
    assertEquals(100.0, usb.highSpeedConstraints().get("diff_pair_gap").minimumUm(), 1e-9);
    assertEquals(150.0, usb.highSpeedConstraints().get("diff_pair_gap").optUm(), 1e-9);
    assertEquals(200.0, usb.highSpeedConstraints().get("diff_pair_gap").maxUm(), 1e-9);
    assertEquals(2500.0, usb.highSpeedConstraints().get("diff_pair_uncoupled").maxUm(), 1e-9);
    assertEquals(500.0, usb.highSpeedConstraints().get("skew").maxUm(), 1e-9);

    KiCadDesignRules.Rule ddr = rules.rules().get(1);
    assertEquals(List.of(), ddr.otherConstraints());
    assertEquals(20000.0, ddr.highSpeedConstraints().get("length").minimumUm(), 1e-9);
    assertEquals(40000.0, ddr.highSpeedConstraints().get("length").maxUm(), 1e-9);
  }

  @Test
  void evaluatesSingleItemConditionWithInDiffPairAndNullB() {
    KiCadRuleCondition diffPairCond = KiCadRuleCondition.parse("A.inDiffPair()");
    KiCadRuleCondition pairScopedCond =
        KiCadRuleCondition.parse("A.NetClass == 'Default' && B.NetClass == 'Default'");
    assertTrue(diffPairCond.unsupportedParts().isEmpty());

    KiCadRuleCondition.Item dpItem =
        new KiCadRuleCondition.Item(
            KiCadRuleCondition.ItemType.TRACK,
            "USB_P",
            "Default",
            null,
            null,
            false,
            null,
            null,
            true);
    KiCadRuleCondition.Item singleItem =
        new KiCadRuleCondition.Item(
            KiCadRuleCondition.ItemType.TRACK, "CLK", "Default", null, null, false);

    assertEquals(KiCadRuleCondition.Tri.TRUE, diffPairCond.evaluateSingle(dpItem));
    assertEquals(KiCadRuleCondition.Tri.FALSE, diffPairCond.evaluateSingle(singleItem));
    assertEquals(KiCadRuleCondition.Tri.UNKNOWN, pairScopedCond.evaluateSingle(singleItem));
  }

  @Test
  void translatesHighSpeedDiffPairLengthAndMatchedGroupRules() throws IOException {
    BasicBoard board = loadBoard(dsn -> dsn.replace("/KN1", "USB_P").replace("/KN2", "USB_N"));
    Net usbP = board.rules.nets.get("USB_P", 1);
    Net usbN = board.rules.nets.get("USB_N", 1);
    assertNotNull(usbP);
    assertNotNull(usbN);
    board.rules.nets.add("DATA0", 1, false);
    board.rules.nets.add("DATA0", 2, false);
    board.rules.nets.add("DATA1", 1, false);

    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "usb_dp"
              (condition "A.inDiffPair() && A.NetName == 'USB_*'")
              (constraint diff_pair_gap (min 0.1mm) (opt 0.18mm))
              (constraint diff_pair_uncoupled (max 3.0mm))
              (constraint skew (max 0.25mm)))
            (rule "data_min"
              (condition "A.NetName == 'DATA*'")
              (constraint length (min 15mm)))
            (rule "data_max"
              (condition "A.NetName == 'DATA*'")
              (constraint length (max 35mm)))
            (rule "data_bus"
              (condition "A.NetName == 'DATA*'")
              (constraint skew (max 0.4mm)))
            (rule "ignored_hs"
              (condition "A.NetName == 'USB_*'")
              (constraint length (max 10mm))
              (severity ignore))
            """,
            "hs_translate.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);

    assertEquals(0, result.translatedRules());
    assertEquals(4, result.translatedHighSpeedRules());

    DifferentialPair pair = board.rules.differentialPairs.findForNet(usbP);
    assertNotNull(pair);
    assertEquals(usbN, pair.negativeNet());
    assertEquals(
        180_000L, PhysicalLengthUnits.boardToNm(pair.coupledSpacing(), board.communication), 100L);
    assertEquals(
        3_000_000L,
        PhysicalLengthUnits.boardToNm(pair.maxUncoupledLength(), board.communication),
        100L);
    assertEquals(
        250_000L, PhysicalLengthUnits.boardToNm(pair.maxSkew(), board.communication), 100L);
    // ignored rule did not set a length constraint on USB_D+
    assertFalse(usbP.hasExplicitLengthConstraint());

    Net data0Sub1 = board.rules.nets.get("DATA0", 1);
    NetLengthConstraint dataLen = data0Sub1.getExplicitLengthConstraint();
    assertNotNull(dataLen);
    assertEquals(
        15_000_000L, PhysicalLengthUnits.boardToNm(dataLen.minLength(), board.communication), 100L);
    assertEquals(
        35_000_000L, PhysicalLengthUnits.boardToNm(dataLen.maxLength(), board.communication), 100L);

    MatchedLengthGroup group = board.rules.matchedLengthGroups.get("data_bus");
    assertNotNull(group);
    assertEquals(List.of("DATA0", "DATA1"), group.netNames());
    assertEquals(400_000L, group.toleranceNm());
  }

  @Test
  void warnsOnOptOnlyLengthAndMaxLessThanMin() throws IOException {
    BasicBoard board = loadBoard();
    board.rules.nets.add("SIG1", 1, false);
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            """
            (version 1)
            (rule "opt_only"
              (condition "A.NetName == 'SIG1'")
              (constraint length (opt 25mm)))
            (rule "inverted_bounds"
              (condition "A.NetName == 'SIG1'")
              (constraint length (min 30mm) (max 10mm)))
            """,
            "hs_warnings.kicad_dru");

    KiCadDesignRulesTranslator.Result result = KiCadDesignRulesTranslator.apply(board, rules);
    assertTrue(
        result.warnings().stream().anyMatch(w -> w.contains("without min/max bounds")),
        result.warnings().toString());
    assertTrue(
        result.warnings().stream().anyMatch(w -> w.contains("is less than min")),
        result.warnings().toString());
  }
}
