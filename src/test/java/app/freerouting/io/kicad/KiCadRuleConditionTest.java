package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.io.kicad.KiCadRuleCondition.Courtyard;
import app.freerouting.io.kicad.KiCadRuleCondition.Item;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The KiCad condition subset: KiCad 10 semantics, three-valued where Freerouting cannot tell. */
class KiCadRuleConditionTest {

  private static final Item MAINS_TRACK =
      new Item(ItemType.TRACK, "/Relay1/COM", "MAINS,Default", null, null, false);
  private static final Item SIGNAL_TRACK =
      new Item(ItemType.TRACK, "/MCU/TX", "Default", null, null, false);
  private static final Item COIL_PAD =
      new Item(ItemType.PAD, "/Relay1/COIL", "Default", "K1", "1", false);
  private static final Item CONTACT_PAD =
      new Item(ItemType.PAD, "/Relay1/COM", "MAINS,Default", "K1", "3", false);
  private static final Item SMD_PAD = new Item(ItemType.PAD, "GND", "Default", "U4", "2", true);

  private static Tri eval(String condition, Item a, Item b) {
    return KiCadRuleCondition.parse(condition).evaluate(a, b);
  }

  @Test
  void compositeNetClassMatchesItsConstituents() {
    String condition = "A.NetClass == 'MAINS' && B.NetClass != 'MAINS'";
    assertEquals(Tri.TRUE, eval(condition, MAINS_TRACK, SIGNAL_TRACK));
    // conditions are commutative, as in KiCad
    assertEquals(Tri.TRUE, eval(condition, SIGNAL_TRACK, MAINS_TRACK));
    assertEquals(Tri.FALSE, eval(condition, MAINS_TRACK, CONTACT_PAD));
    assertEquals(Tri.TRUE, eval("A.NetClass == 'MAINS,Default'", MAINS_TRACK, SIGNAL_TRACK));
    assertEquals(Tri.TRUE, eval("A.NetClass == 'mains'", MAINS_TRACK, MAINS_TRACK));
    assertEquals(Tri.TRUE, eval("A.hasNetclass('MAINS')", MAINS_TRACK, MAINS_TRACK));
  }

  @Test
  void wildcardsAndFootprints() {
    String sameRelay = "A.NetName == '/Relay1/*' && B.memberOfFootprint('K1') && A.Type == 'Track'";
    assertEquals(Tri.TRUE, eval(sameRelay, MAINS_TRACK, COIL_PAD));
    assertEquals(Tri.FALSE, eval(sameRelay, MAINS_TRACK, SMD_PAD));
    assertEquals(Tri.TRUE, eval("A.memberOfFootprint('K?')", COIL_PAD, COIL_PAD));
    assertEquals(Tri.TRUE, eval("A.Pad_Type == 'SMD' && !A.isPlated()", SMD_PAD, SMD_PAD));
    assertEquals(Tri.TRUE, eval("A.Pad_Type == 'Through-hole'", COIL_PAD, COIL_PAD));
  }

  @Test
  void padExportedAsKeepoutHasAnUnknownNumberAndPlating() {
    // a pad without net that the KiCad export wrote as a keepout of its footprint
    Item keepout = new Item(ItemType.PAD, "", "Default", "K1", null, false);
    assertEquals(Tri.UNKNOWN, eval("A.Pad_Number == '1'", keepout, keepout));
    assertEquals(Tri.UNKNOWN, eval("A.Pad_Number != '1'", keepout, keepout));
    assertEquals(Tri.UNKNOWN, eval("A.Pad_Type == 'Through-hole'", keepout, keepout));
    assertEquals(Tri.UNKNOWN, eval("A.isPlated()", keepout, keepout));
    assertEquals(Tri.UNKNOWN, eval("A.Pad_Number == B.Pad_Number", keepout, COIL_PAD));
    // what the design gives stays known
    assertEquals(
        Tri.TRUE,
        eval(
            "A.memberOfFootprint('K1') && A.Type == 'Pad' && A.NetName != 'GND'",
            keepout,
            keepout));
    assertEquals(Tri.FALSE, eval("A.Pad_Number == '1'", SIGNAL_TRACK, SIGNAL_TRACK));
  }

  @Test
  void footprintSelectorWithColonMatchesTheLibraryIdentifier() {
    Item connector = new Item(ItemType.PAD, "/RF", "Default", "J1", "1", true, "sma-j:SMA-J");
    String around = "A.memberOfFootprint('sma-j:SMA-J') && !B.memberOfFootprint('sma-j:SMA-J')";
    assertEquals(Tri.TRUE, eval(around, connector, SMD_PAD));
    assertEquals(Tri.FALSE, eval(around, SMD_PAD, SMD_PAD));
    assertEquals(Tri.TRUE, eval("A.memberOfFootprint('sma-j:*')", connector, connector));
    // without a ':' the selector is a reference only, as in KiCad
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('SMA-J')", connector, connector));
    // with a ':' the selector matches only the library identifier, not a colliding reference
    Item collidingRef =
        new Item(ItemType.PAD, "/RF", "Default", "sma-j:SMA-J", "1", true, "other:Footprint");
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('sma-j:SMA-J')", collidingRef, collidingRef));
    // library identifier matching is case-sensitive (both literal and wildcard)
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('sma-j:sma-j')", connector, connector));
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('SMA-J:*')", connector, connector));
    // an item without a footprint is never a member
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('sma-j:*')", MAINS_TRACK, MAINS_TRACK));
  }

  @Test
  void functionsMatchCaseSensitivelyLikeWxStringMatches() {
    // KiCad tests memberOfFootprint and hasNetclass with wxString::Matches, which is
    // case-sensitive, while '==' and '!=' compare without case (WildCompareString)
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('k1')", COIL_PAD, COIL_PAD));
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('k?')", COIL_PAD, COIL_PAD));
    assertEquals(Tri.TRUE, eval("!A.memberOfFootprint('k1')", COIL_PAD, COIL_PAD));
    assertEquals(Tri.TRUE, eval("A.memberOfFootprint('K1')", COIL_PAD, COIL_PAD));
    Item connector = new Item(ItemType.PAD, "/RF", "Default", "J1", "1", true, "sma-j:SMA-J");
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('SMA-J:SMA-J')", connector, connector));
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('sma-j:sma-*')", connector, connector));
    assertEquals(Tri.TRUE, eval("A.memberOfFootprint('sma-j:SMA-*')", connector, connector));
    assertEquals(Tri.FALSE, eval("A.hasNetclass('mains')", MAINS_TRACK, MAINS_TRACK));
    assertEquals(Tri.TRUE, eval("A.hasNetclass('MAI*')", MAINS_TRACK, MAINS_TRACK));
    assertEquals(Tri.TRUE, eval("A.Reference == 'k1'", COIL_PAD, COIL_PAD));
    assertEquals(Tri.TRUE, eval("A.NetName == '/relay1/*'", MAINS_TRACK, MAINS_TRACK));
  }

  @Test
  void footprintPossiblyRenamedByTheExportIsUnknownWhereTheNamesDisagree() {
    // KiCad exports a second footprint P1 as P1_1: its real reference may be P1 or P1_1
    Item renamed = new Item(ItemType.PAD, "GND", "Default", "P1_1", "1", true, null, "P1");
    String around = "A.memberOfFootprint('P1') && !B.memberOfFootprint('P1')";
    assertEquals(Tri.UNKNOWN, eval(around, renamed, SMD_PAD));
    assertEquals(Tri.UNKNOWN, eval("A.memberOfFootprint('P1_1')", renamed, renamed));
    assertEquals(Tri.UNKNOWN, eval("A.Reference == 'P1'", renamed, renamed));
    assertEquals(Tri.UNKNOWN, eval("A.Parent == 'P1'", renamed, renamed));
    // both names agree: the result is known
    assertEquals(Tri.TRUE, eval("A.memberOfFootprint('P*')", renamed, renamed));
    assertEquals(Tri.FALSE, eval("A.memberOfFootprint('U4')", renamed, renamed));
    assertEquals(Tri.TRUE, eval("A.NetName == 'GND'", renamed, renamed));
    // the signature tells the renamed pad from a pad that is surely P1_1
    Item plain = new Item(ItemType.PAD, "GND", "Default", "P1_1", "1", true);
    KiCadRuleCondition condition = KiCadRuleCondition.parse(around);
    assertNotEquals(condition.signature(plain), condition.signature(renamed));
    assertTrue(condition.testsTheFootprint());
    assertFalse(KiCadRuleCondition.parse("A.NetName == 'GND'").testsTheFootprint());
  }

  @Test
  void propertiesAnItemDoesNotHaveAreNeitherEqualNorUnequal() {
    // A.Reference resolves to the footprint for a pad, and is undefined for a track
    assertEquals(Tri.TRUE, eval("A.Reference == 'K1'", COIL_PAD, COIL_PAD));
    assertEquals(Tri.FALSE, eval("A.Reference == 'K1'", MAINS_TRACK, MAINS_TRACK));
    assertEquals(Tri.FALSE, eval("A.Reference != 'K1'", MAINS_TRACK, MAINS_TRACK));
    assertEquals(Tri.FALSE, eval("A.Pad_Type != 'SMD'", MAINS_TRACK, MAINS_TRACK));
  }

  @Test
  void whatFreeroutingCannotEvaluateIsUnknownAndReported() {
    KiCadRuleCondition geometric =
        KiCadRuleCondition.parse("A.NetClass == 'MAINS' && A.intersectsArea('zone')");
    assertEquals(Tri.UNKNOWN, geometric.evaluate(MAINS_TRACK, SIGNAL_TRACK));
    assertEquals(Tri.FALSE, geometric.evaluate(SIGNAL_TRACK, SIGNAL_TRACK));
    assertTrue(geometric.unsupportedParts().getFirst().contains("intersectsArea"));

    KiCadRuleCondition numeric = KiCadRuleCondition.parse("A.Track_Width > 0.3mm");
    assertEquals(Tri.UNKNOWN, numeric.evaluate(MAINS_TRACK, SIGNAL_TRACK));
    assertEquals(1, numeric.unsupportedParts().size());

    KiCadRuleCondition broken = KiCadRuleCondition.parse("A.NetClass == 'MAINS");
    assertEquals(Tri.UNKNOWN, broken.evaluate(MAINS_TRACK, SIGNAL_TRACK));
    assertTrue(broken.unsupportedParts().getFirst().startsWith("unparsable"));

    assertTrue(KiCadRuleCondition.parse("A.NetName == B.NetName").unsupportedParts().isEmpty());
  }

  @Test
  void courtyardFunctionsTestTheCourtyardsAnItemTouches() {
    Item escape =
        new Item(
            ItemType.TRACK,
            "/DDR/DQ0",
            "Default",
            null,
            null,
            false,
            null,
            null,
            List.of(
                new Courtyard("U2", "Package_BGA:BGA-484", Tri.TRUE, Tri.FALSE),
                new Courtyard("C7", "Capacitor_SMD:C_0402", Tri.UNKNOWN, Tri.FALSE)));
    Item elsewhere =
        new Item(ItemType.TRACK, "/DDR/DQ0", "Default", null, null, false, null, null, List.of());

    assertEquals(Tri.TRUE, eval("A.intersectsCourtyard('U2')", escape, elsewhere));
    assertEquals(Tri.FALSE, eval("A.intersectsCourtyard('U2')", elsewhere, elsewhere));
    assertEquals(Tri.TRUE, eval("A.intersectsFrontCourtyard('U?')", escape, escape));
    assertEquals(Tri.FALSE, eval("A.intersectsBackCourtyard('U2')", escape, escape));
    assertEquals(Tri.TRUE, eval("A.insideCourtyard('U2')", escape, escape));
    // near the edge of a courtyard
    assertEquals(Tri.UNKNOWN, eval("A.intersectsCourtyard('C7')", escape, escape));
    // with a ':', the library identifier; both case-sensitive
    assertEquals(Tri.TRUE, eval("A.intersectsCourtyard('Package_BGA:*')", escape, escape));
    assertEquals(Tri.FALSE, eval("A.intersectsCourtyard('u2')", escape, escape));
    // A names the first item of the pair and B the second, a footprint only if that item is one,
    // which a copper item never is, and not a footprint whose reference is B
    Item inB =
        new Item(
            ItemType.TRACK,
            "/DDR/DQ0",
            "Default",
            null,
            null,
            false,
            null,
            null,
            List.of(new Courtyard("B", "", Tri.TRUE, Tri.FALSE)));
    assertEquals(Tri.FALSE, eval("A.intersectsCourtyard('B')", inB, inB));
    // a component class: unknown where a courtyard may be touched
    assertEquals(Tri.UNKNOWN, eval("A.intersectsCourtyard('${CLASS:BGA}')", escape, escape));
    assertEquals(Tri.FALSE, eval("A.intersectsCourtyard('${CLASS:BGA}')", elsewhere, elsewhere));
    // the courtyards of an item the router may move are unknown
    assertEquals(Tri.UNKNOWN, eval("A.intersectsCourtyard('U2')", SIGNAL_TRACK, SIGNAL_TRACK));

    KiCadRuleCondition condition = KiCadRuleCondition.parse("A.intersectsCourtyard('U2')");
    assertTrue(condition.unsupportedParts().isEmpty());
    assertTrue(condition.testsTheCourtyard());
    assertFalse(KiCadRuleCondition.parse("A.memberOfFootprint('U2')").testsTheCourtyard());
    assertTrue(
        KiCadRuleCondition.parse("A.intersectsCourtyard('${CLASS:BGA}')")
            .unsupportedParts()
            .getFirst()
            .contains("component class"));
    assertNotEquals(condition.signature(escape), condition.signature(elsewhere));
  }

  @Test
  void signatureSeparatesWhatTheConditionTellsApart() {
    KiCadRuleCondition condition =
        KiCadRuleCondition.parse(
            "A.NetClass == 'MAINS' && B.NetClass != 'MAINS' && A.memberOfFootprint('K1')");
    Item otherMainsTrack =
        new Item(ItemType.TRACK, "/Relay2/COM", "MAINS,Default", null, null, false);
    assertEquals(condition.signature(MAINS_TRACK), condition.signature(otherMainsTrack));
    assertNotEquals(condition.signature(MAINS_TRACK), condition.signature(CONTACT_PAD));
    assertNotEquals(condition.signature(SIGNAL_TRACK), condition.signature(MAINS_TRACK));
  }
}
