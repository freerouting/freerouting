package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.io.kicad.KiCadRuleCondition.Item;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Unit tests for WS2: {@code disallow} constraints and spatial rule-area conditions. */
class KiCadDesignRulesWs2Test {

  @Test
  void parsesDisallowConstraintsCaseInsensitively() {
    KiCadDesignRules rules =
        KiCadDesignRules.parse(
            "(version 1)\n"
                + "(rule \"NO_RF_VIA\"\n"
                + "  (condition \"A.NetClass == 'RF'\")\n"
                + "  (constraint disallow via Track))",
            "disallow.kicad_dru");

    assertEquals(1, rules.rules().size());
    KiCadDesignRules.Rule rule = rules.rules().getFirst();
    assertTrue(rule.disallows("via"));
    assertTrue(rule.disallows("VIA"));
    assertTrue(rule.disallows("track"));
    assertFalse(rule.disallows("pad"));
    assertTrue(rule.otherConstraints().isEmpty());
  }

  @Test
  void evaluatesIntersectsAreaAndWithinConditions() {
    KiCadRuleCondition intersects = KiCadRuleCondition.parse("A.intersectsArea('RF_KEEPOUT')");
    KiCadRuleCondition within = KiCadRuleCondition.parse("A.within('HV_ZONE')");

    assertTrue(intersects.unsupportedParts().isEmpty());
    assertTrue(within.unsupportedParts().isEmpty());

    Item inside =
        new Item(
            ItemType.TRACK,
            "RF1",
            "RF",
            null,
            null,
            false,
            null,
            null,
            false,
            null,
            Map.of("rf_keepout", Tri.TRUE, "hv_zone", Tri.FALSE));

    assertEquals(Tri.TRUE, intersects.evaluate(inside));
    assertEquals(Tri.FALSE, within.evaluate(inside));

    Item unknownArea =
        new Item(ItemType.TRACK, "RF1", "RF", null, null, false, null, null, false, null, Map.of());
    assertEquals(Tri.UNKNOWN, intersects.evaluate(unknownArea));
    assertEquals(Tri.UNKNOWN, within.evaluate(unknownArea));
  }
}
