package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.kicad.KiCadDesignRules;
import app.freerouting.io.kicad.KiCadRuleCondition.Item;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfKiCadRulePrintTest {

  @Test
  void oneClassPlusDefaultMatchesThatClassAndNotTheJoinedName() {
    RoutingBoard board = load(classDsn("RF_50V,Default", "ANT", "SIG", "GND"));
    String text = printedRule(board);
    assertFalse(text.contains("RF_50V,Default"));
    assertFalse(text.contains("hasExactNetclass"));
    assertTrue(text.contains("A.hasNetclass('RF_50V')"));
    assertFalse(text.contains("hasNetclass('Default')"));

    KiCadDesignRules rules = readBack(text);
    Item rf = track("ANT", "RF_50V,Default");
    Item other = track("GND", "SIG");
    assertTrue(applies(rules, rf, other));
    assertFalse(applies(rules, other, track("SIG", "SIG")));
    assertClearanceNotLowered(board, rules);
  }

  @Test
  void twoClassesPlusDefaultRequireBothClasses() {
    RoutingBoard board = load(classDsn("RF_50V,RF_FAST,Default", "ANT", "SIG", "GND"));
    String text = printedRule(board);
    assertTrue(text.contains("A.hasNetclass('RF_50V') && A.hasNetclass('RF_FAST')"));
    assertFalse(text.contains("Default"));
    assertFalse(text.contains("hasExactNetclass"));

    KiCadDesignRules rules = readBack(text);
    assertTrue(applies(rules, track("ANT", "RF_50V,RF_FAST,Default"), track("GND", "SIG")));
    assertFalse(applies(rules, track("ANT", "RF_50V,Default"), track("GND", "SIG")));
    assertClearanceNotLowered(board, rules);
  }

  @Test
  void netLabelNamesTheNet() {
    RoutingBoard board = load(labelDsn());
    String text = printedRule(board);
    assertTrue(text.contains("A.NetName == 'RF_50V'"));
    assertFalse(text.contains("hasNetclass"));

    KiCadDesignRules rules = readBack(text);
    assertTrue(applies(rules, track("RF_50V", "Default"), track("GND", "Default")));
    assertFalse(applies(rules, track("GND", "Default"), track("SIG", "Default")));
    assertClearanceNotLowered(board, rules);
  }

  @Test
  void pairOfRfNetsIsLastAndMatchesBothNets() {
    RoutingBoard board = load(twoRfDsn());
    String text = printedRule(board);
    KiCadDesignRules rules = readBack(text);
    assertTrue(rules.rules().size() >= 2);
    KiCadDesignRules.Rule first = rules.rules().getFirst();
    KiCadDesignRules.Rule last = rules.rules().getLast();
    assertTrue(first.clearanceUm() < last.clearanceUm());

    Item left = track("A", "RF_50V");
    Item right = track("B", "RF_400V");
    Item ground = track("GND", "SIG");
    assertTrue(matches(first, left, ground));
    assertTrue(matches(last, left, right));
    assertFalse(matches(last, left, ground));
    assertFalse(matches(last, right, ground));
    assertClearanceNotLowered(board, rules);
  }

  private static String printedRule(RoutingBoard board) {
    RfBoardSetup.apply(board, false, 20.0, null, false, true, "none", 1.0);
    Map<Integer, Integer> raised = new LinkedHashMap<>();
    for (RfNetResult result : board.rules.getRfNetResults()) {
      Net net = board.rules.nets.get(result.netName(), 1);
      if (net != null && net.getNetClass() != null) {
        raised.put(net.netNumber, net.getNetClass().getTraceClearanceClass());
      }
    }
    String text = RfVoltageClearance.kiCadRuleText(board, raised);
    assertTrue(text.startsWith("(version 1)"));
    return text;
  }

  private static KiCadDesignRules readBack(String text) {
    KiCadDesignRules rules = KiCadDesignRules.parse(text, "rf.kicad_dru");
    assertTrue(rules.warnings().isEmpty(), rules.warnings().toString());
    for (KiCadDesignRules.Rule rule : rules.rules()) {
      assertTrue(rule.warnings().isEmpty(), rule.warnings().toString());
      assertTrue(rule.condition() != null && rule.condition().unsupportedParts().isEmpty());
    }
    return rules;
  }

  private static boolean applies(KiCadDesignRules rules, Item first, Item second) {
    for (KiCadDesignRules.Rule rule : rules.rules()) {
      if (matches(rule, first, second)) {
        return true;
      }
    }
    return false;
  }

  private static boolean matches(KiCadDesignRules.Rule rule, Item first, Item second) {
    return rule.condition().evaluate(first, second) == Tri.TRUE;
  }

  private static void assertClearanceNotLowered(RoutingBoard board, KiCadDesignRules rules) {
    for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
      Net left = board.rules.nets.get(i);
      if (left == null || left.getNetClass() == null) {
        continue;
      }
      for (int j = i + 1; j <= board.rules.nets.maxNetNumber(); j++) {
        Net right = board.rules.nets.get(j);
        if (right == null || right.getNetClass() == null) {
          continue;
        }
        double required =
            PhysicalLengthUnits.boardToMm(
                board.rules.clearanceMatrix.getValue(
                    left.getNetClass().getTraceClearanceClass(),
                    right.getNetClass().getTraceClearanceClass(),
                    0,
                    false),
                board.communication);
        Double applied = null;
        Item first = track(left.name, kicadClass(left));
        Item second = track(right.name, kicadClass(right));
        for (KiCadDesignRules.Rule rule : rules.rules()) {
          if (matches(rule, first, second)) {
            applied = rule.clearanceUm() / 1000.0;
          }
        }
        if (applied != null) {
          assertTrue(
              applied + 1.0e-6 >= required,
              left.name + " to " + right.name + " printed " + applied + " below " + required);
        }
      }
    }
  }

  private static String kicadClass(Net net) {
    String export = net.getNetClass().getExportName();
    return export == null || export.isBlank() ? "Default" : export;
  }

  private static Item track(String net, String netClass) {
    return new Item(ItemType.TRACK, net, netClass, null, null, false);
  }

  private static RoutingBoard load(String dsn) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static String classDsn(String rfClass, String rfNet, String otherClass, String otherNet) {
    return boardDsn(
        "(net "
            + rfNet
            + " (pins U1-1 U2-1))\n"
            + "        (net "
            + otherNet
            + " (pins U3-1 U4-1))\n"
            + "        (class "
            + rfClass
            + " "
            + rfNet
            + "\n        )\n"
            + "        (class "
            + otherClass
            + " "
            + otherNet
            + "\n        )");
  }

  private static String labelDsn() {
    return boardDsn(
        """
        (net RF_50V (pins U1-1 U2-1))
                (net GND (pins U3-1 U4-1))
                (net SIG (pins U5-1 U6-1))
                (class Default RF_50V GND SIG
                )""");
  }

  private static String twoRfDsn() {
    return boardDsn(
        """
        (net A (pins U1-1 U2-1))
                (net B (pins U3-1 U4-1))
                (net GND (pins U5-1 U6-1))
                (class RF_50V A
                )
                (class RF_400V B
                )
                (class SIG GND
                )""");
  }

  private static String boardDsn(String network) {
    return """
        (pcb rf.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu
              (type signal)
              (property
                (index 0)
              )
            )
            (boundary
              (path pcb 0  0 0  40000 0  40000 20000  0 20000  0 0)
            )
            (rule
              (width 250)
              (clearance 200)
            )
          )
          (placement
            (component PAD
              (place U1 2000 5000 front 0)
              (place U2 8000 5000 front 0)
              (place U3 2000 15000 front 0)
              (place U4 8000 15000 front 0)
              (place U5 20000 5000 front 0)
              (place U6 28000 5000 front 0)
            )
          )
          (library
            (image PAD
              (pin CirclePad_F_800_um 1 0 0)
            )
            (padstack CirclePad_F_800_um
              (shape (circle F.Cu 800))
              (attach off)
            )
          )
          (network
            %s
          )
        )
        """
        .formatted(network);
  }
}
