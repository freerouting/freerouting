package app.freerouting.io.specctra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.junit.jupiter.api.Test;

class HighSpeedRulesRoundTripTest {

  private static RoutingBoard createBoard() {
    Layer[] layers = {new Layer("F.Cu", true, 0.0), new Layer("B.Cu", true, 1.6)};
    LayerStructure ls = new LayerStructure(layers);
    ClearanceMatrix cm = ClearanceMatrix.getDefaultInstance(ls, 1500);
    BoardRules rules = new BoardRules(ls, cm);
    rules.createDefaultNetClass();
    Communication comm =
        new Communication(
            Unit.MM,
            10_000,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(1.0, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    RoutingBoard board =
        new RoutingBoard(
            new IntBox(0, 0, 1_000_000, 1_000_000),
            ls,
            new PolylineShape[] {TileShape.getInstance(0, 0, 1_000_000, 1_000_000)},
            1,
            rules,
            comm);
    board.library.padstacks = new app.freerouting.core.library.Padstacks(ls);
    return board;
  }

  @Test
  void rulesWriterAndReaderRoundTripDiffPairsMatchedGroupsAndNetConstraints() throws Exception {
    RoutingBoard source = createBoard();
    Net d0 = source.rules.nets.add("DDR_D0", 1, false);
    Net d1 = source.rules.nets.add("DDR_D1", 1, false);
    Net usbP = source.rules.nets.add("USB_P", 1, false);
    Net usbN = source.rules.nets.add("USB_N", 1, false);

    double mm = source.communication.getResolution(Unit.MM);
    d0.setLengthConstraint(new NetLengthConstraint(10.0 * mm, 25.0 * mm));
    d0.setMeanderConstraint(
        NetMeanderConstraint.ofMm(0.3, 1.2, 0.8, CornerStyle.CHAMFER, 50.0, true, mm));

    source.rules.differentialPairs.add(
        new DifferentialPair(usbP, usbN, "USB", 0.2 * mm, 0.15 * mm, 4.0 * mm, 2.5));

    source.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(
            "DDR_DATA",
            List.of("DDR_D0", "DDR_D1"),
            PhysicalLengthUnits.mmToNm(0.5),
            0.02,
            PhysicalLengthUnits.mmToNm(30.0),
            3.5,
            180.0,
            5.0,
            800_000_000.0));

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    RulesWriter.write(source, out, "test_design");

    RoutingBoard target = createBoard();
    target.rules.nets.add("DDR_D0", 1, false);
    target.rules.nets.add("DDR_D1", 1, false);
    target.rules.nets.add("USB_P", 1, false);
    target.rules.nets.add("USB_N", 1, false);

    assertTrue(
        RulesReader.read(new ByteArrayInputStream(out.toByteArray()), "test_design", target));

    MatchedLengthGroup g = target.rules.matchedLengthGroups.get("DDR_DATA");
    assertNotNull(g);
    assertEquals(List.of("DDR_D0", "DDR_D1"), g.netNames());
    assertEquals(PhysicalLengthUnits.mmToNm(0.5), g.toleranceNm());
    assertEquals(0.02, g.ratioTolerance(), 1e-6);
    assertEquals(PhysicalLengthUnits.mmToNm(30.0), g.targetLengthNm());
    assertEquals(3.5, g.minSelfSpacingFactor(), 1e-6);
    assertEquals(180.0, g.targetDelayPs(), 1e-6);
    assertEquals(5.0, g.tolerancePs(), 1e-6);
    assertEquals(800_000_000.0, g.phaseFrequencyHz(), 1e-3);

    DifferentialPair pair =
        target.rules.differentialPairs.findForNet(target.rules.nets.get("USB_P").iterator().next());
    assertNotNull(pair);
    assertEquals(0.2 * mm, pair.coupledSpacing(), 2.0);
    assertEquals(0.15 * mm, pair.maxSkew(), 2.0);
    assertEquals(4.0 * mm, pair.maxUncoupledLength(), 2.0);
    assertEquals(2.5, pair.maxSkewPs(), 1e-6);

    Net restoredD0 = target.rules.nets.get("DDR_D0").iterator().next();
    assertTrue(restoredD0.hasExplicitLengthConstraint());
    assertEquals(10.0 * mm, restoredD0.getExplicitLengthConstraint().minLength(), 2.0);
    assertEquals(25.0 * mm, restoredD0.getExplicitLengthConstraint().maxLength(), 2.0);
    assertTrue(restoredD0.hasExplicitMeanderConstraint());
    assertEquals(CornerStyle.CHAMFER, restoredD0.getExplicitMeanderConstraint().cornerStyle());
    assertTrue(restoredD0.getExplicitMeanderConstraint().singleSided());
  }
}
