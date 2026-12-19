package app.freerouting.autoroute.path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaPolicy;
import app.freerouting.rules.ViaRule;
import java.util.List;
import org.junit.jupiter.api.Test;

class ViaSelectionPolicyTest {

  private static BoardRules fourLayerRules(LayerStructure layerStructure) {
    ClearanceMatrix clearances = ClearanceMatrix.getDefaultInstance(layerStructure, 200);
    return new BoardRules(layerStructure, clearances);
  }

  @Test
  void ordersByPreferredSpanThenCostThenTightestSpanAndFiltersBuried() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", true),
      new Layer("In2.Cu", true),
      new Layer("B.Cu", true)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    BoardRules rules = fourLayerRules(layerStructure);
    Padstacks padstacks = new Padstacks(layerStructure);
    ConvexShape pad = new Circle(new IntPoint(0, 0), 250);

    Padstack throughPad =
        padstacks.add("through", new ConvexShape[] {pad, pad, pad, pad}, true, false);
    Padstack buriedPad =
        padstacks.add("buried", new ConvexShape[] {null, pad, pad, null}, true, false);
    Padstack blindPad =
        padstacks.add("blind_top", new ConvexShape[] {pad, pad, pad, null}, true, false);

    ViaInfo through = new ViaInfo("through", throughPad, 1, true, rules);
    ViaInfo buried = new ViaInfo("buried", buriedPad, 1, true, rules);
    ViaInfo blind = new ViaInfo("blind_top", blindPad, 1, true, rules);

    ViaRule rule = new ViaRule("default");
    rule.appendVia(through);
    rule.appendVia(blind);
    rule.appendVia(buried);

    // Equal cost, no preferred span -> tightest span wins: buried [1,2] < blind [0,2] < through
    // [0,3]
    List<ViaInfo> tightestFirst =
        ViaSelectionPolicy.orderedCandidates(rule, 1, 2, true, null, null, null);
    assertEquals(List.of(buried, blind, through), tightestFirst);

    // Lower cost on through-hole -> cost beats tightest span when no preferred span is given
    List<ViaInfo> cheaperThrough =
        ViaSelectionPolicy.orderedCandidates(
            rule, 1, 2, true, null, null, via -> via == through ? 50 : 75);
    assertEquals(List.of(through, buried, blind), cheaperThrough);

    // Exact preferred drill span [1, 2] -> buried wins even when through-hole is listed first
    List<ViaInfo> preferredBuried =
        ViaSelectionPolicy.orderedCandidates(
            rule, 1, 2, true, 1, 2, via -> via == through ? 50 : 75);
    assertEquals(buried, preferredBuried.get(0));

    // buriedViasAllowed == false -> buried excluded completely
    List<ViaInfo> noBuried = ViaSelectionPolicy.orderedCandidates(rule, 1, 2, false, 1, 2, null);
    assertEquals(List.of(blind, through), noBuried);
    assertTrue(noBuried.stream().noneMatch(v -> v == buried));
  }

  @Test
  void filtersBlindByPolicyAndLayerCount() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", true),
      new Layer("In2.Cu", true),
      new Layer("B.Cu", true)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    BoardRules rules = fourLayerRules(layerStructure);
    Padstacks padstacks = new Padstacks(layerStructure);
    ConvexShape pad = new Circle(new IntPoint(0, 0), 250);

    Padstack throughPad =
        padstacks.add("through", new ConvexShape[] {pad, pad, pad, pad}, true, false);
    Padstack blindPad =
        padstacks.add("blind_top", new ConvexShape[] {pad, pad, null, null}, true, false);

    ViaInfo through = new ViaInfo("through", throughPad, 1, true, rules);
    ViaInfo blind = new ViaInfo("blind_top", blindPad, 1, true, rules);

    ViaRule rule = new ViaRule("default");
    rule.appendVia(through);
    rule.appendVia(blind);

    // blindViasAllowed == false -> blind excluded completely
    List<ViaInfo> noBlind =
        ViaSelectionPolicy.orderedCandidates(rule, 0, 1, false, true, 4, 0, 1, null);
    assertEquals(List.of(through), noBlind);

    // layerCount == 2 -> blind excluded regardless of flag
    List<ViaInfo> twoLayer =
        ViaSelectionPolicy.orderedCandidates(rule, 0, 1, true, true, 2, 0, 1, null);
    assertEquals(List.of(through), twoLayer);

    // blindViasAllowed == true on 4L with lower cost on blind -> blind ranks first
    List<ViaInfo> blindCheaper =
        ViaSelectionPolicy.orderedCandidates(
            rule, 0, 1, true, true, 4, null, null, via -> via == blind ? 30 : 50);
    assertEquals(List.of(blind, through), blindCheaper);
  }

  @Test
  void filtersMicroviaByPolicyAndPreservesDrilledBlind() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", true),
      new Layer("In2.Cu", true),
      new Layer("B.Cu", true)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    BoardRules rules = fourLayerRules(layerStructure);
    Padstacks padstacks = new Padstacks(layerStructure);
    ConvexShape pad = new Circle(new IntPoint(0, 0), 250);
    ConvexShape uviaPad = new Circle(new IntPoint(0, 0), 100);

    Padstack throughPad =
        padstacks.add("through", new ConvexShape[] {pad, pad, pad, pad}, true, false);
    Padstack drilledBlindPad =
        padstacks.add("blind_0_1", new ConvexShape[] {pad, pad, null, null}, true, false);
    Padstack microviaPad =
        padstacks.add("uvia_0_1", new ConvexShape[] {uviaPad, uviaPad, null, null}, true, false);
    microviaPad.setMicrovia(true);

    ViaInfo through = new ViaInfo("through", throughPad, 1, true, rules);
    ViaInfo drilledBlind = new ViaInfo("blind_0_1", drilledBlindPad, 1, true, rules);
    ViaInfo microvia = new ViaInfo("uvia_0_1", microviaPad, 1, true, rules);

    ViaRule rule = new ViaRule("default");
    rule.appendVia(through);
    rule.appendVia(drilledBlind);
    rule.appendVia(microvia);

    // microviasAllowed == false -> microvia excluded, drilled [0, 1] blind preserved
    List<ViaInfo> noMicrovia =
        ViaSelectionPolicy.orderedCandidates(
            rule, 0, 1, new ViaPolicy(true, true, false, false, 4), 0, 1, null);
    assertEquals(List.of(drilledBlind, through), noMicrovia);

    // blindViasAllowed == false, microviasAllowed == true -> drilled blind excluded, microvia kept
    List<ViaInfo> microviaOnly =
        ViaSelectionPolicy.orderedCandidates(
            rule, 0, 1, new ViaPolicy(false, true, true, false, 4), 0, 1, null);
    assertEquals(List.of(microvia, through), microviaOnly);

    // Both allowed, microvia cheaper -> microvia ranks first
    List<ViaInfo> microviaCheaper =
        ViaSelectionPolicy.orderedCandidates(
            rule,
            0,
            1,
            new ViaPolicy(true, true, true, false, 4),
            null,
            null,
            via -> via == microvia ? 40 : (via == drilledBlind ? 65 : 50));
    assertEquals(List.of(microvia, through, drilledBlind), microviaCheaper);
  }
}
