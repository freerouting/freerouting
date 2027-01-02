package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.PlacementTestBoard.Pad;
import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.rules.RfPartKind;
import org.junit.jupiter.api.Test;

class RfPlacementRolesTest {

  private static PlacementTestBoard board(String rail, String signal) {
    PlacementTestBoard board = new PlacementTestBoard(40, 30);
    board.part(
        "U1",
        10,
        10,
        true,
        new Pad("1", -2, -1, rail),
        new Pad("2", -2, 1, "GND"),
        new Pad("3", 2, -1, signal),
        new Pad("4", 2, 1, "OTHER"));
    board.two("C1", 30, 20, false, rail, "GND");
    board.two("R1", 30, 10, false, signal, "OTHER");
    return board;
  }

  private static NetLink link(RfPlacementModel model, String name) {
    return model.nets.stream().filter(l -> l.name.equals(name)).findFirst().orElse(null);
  }

  private static Part part(RfPlacementModel model, String name) {
    return model.parts.stream().filter(p -> p.name.equals(name)).findFirst().orElseThrow();
  }

  private static String plane(String net, int size) {
    return "(plane "
        + net
        + " (polygon B.Cu 0 0 0 "
        + size
        + " 0 "
        + size
        + " -"
        + size
        + " 0 -"
        + size
        + " 0 0))";
  }

  @Test
  void rfNeedsValuesAClassOrASetting() {
    RfPlacementModel plain = RfPlacementModel.build(board("VCC", "RF_SWR").dsnJob(null));
    assertFalse(link(plain, "RF_SWR").rf);

    PlacementTestBoard named = board("VCC", "SIG");
    named.netClass = "RF";
    assertTrue(link(RfPlacementModel.build(named.dsnJob(null)), "SIG").rf);

    PlacementTestBoard other = board("VCC", "SIG");
    other.netClass = "MATCHING";
    assertFalse(link(RfPlacementModel.build(other.dsnJob(null)), "SIG").rf);
    RoutingJob job = other.dsnJob(null);
    job.routerSettings.rf.layoutRfNets = new String[] {"matching"};
    job.routerSettings.rf.layoutRfWeight = 7.0;
    NetLink chosen = link(RfPlacementModel.build(job), "SIG");
    assertTrue(chosen.rf);
    assertEquals(7.0, chosen.weight);

    job = board("VCC", "ANT_1").dsnJob(null);
    job.routerSettings.rf.layoutRfNets = new String[] {"ANT_*"};
    RfPlacementModel model = RfPlacementModel.build(job);
    assertTrue(link(model, "ANT_1").rf);
    assertFalse(link(model, "OTHER").rf);
  }

  @Test
  void supplyNamesHelp() {
    for (String name : new String[] {"+5V", "3V3", "3.3V", "12V", "VBAT", "VSYS", "V_MAIN"}) {
      assertTrue(RfPlacementNets.supplyName(name), name);
    }
    for (String name : new String[] {"3V3_EN", "5V_PG", "SDA", "VIDEO"}) {
      assertFalse(RfPlacementNets.supplyName(name), name);
    }
    assertTrue(RfPlacementNets.groundName("/sheet/GND"));
    assertFalse(RfPlacementNets.groundName("SIGNAL"));
  }

  @Test
  void powerPinsMarkASupplyWhateverItsName() {
    RoutingJob job = board("RAIL", "SIG").dsnJob(null);
    job.kicadFootprintPages =
        KiCadFootprintPages.parse(
            "(kicad_pcb (footprint \"Lib:QFN-16\" (property \"Reference\" \"U1\")"
                + " (pad \"1\" smd rect (net 1 \"RAIL\") (pinfunction \"VS\")"
                + " (pintype \"power_in\"))"
                + " (pad \"3\" smd rect (net \"SIG\") (pintype \"output\"))))");
    RfPlacementModel model = RfPlacementModel.build(job);
    assertTrue(link(model, "RAIL").supply);
    assertFalse(link(model, "SIG").supply);
    assertEquals(0.15, link(model, "RAIL").weight);
    RfCircuitPlacement.addTerms(model);
    assertTrue(model.links.containsKey(part(model, "C1")));
  }

  @Test
  void liveBoardKeepsThePinTypesOfTheBoardFile() {
    KiCadFootprintPages live =
        KiCadFootprintPages.fromJson(
            "{\"components\":[{\"reference\":\"U1\",\"sheetName\":\"/Live/\"}]}");
    KiCadFootprintPages file =
        KiCadFootprintPages.parse(
            "(kicad_pcb (footprint \"Lib:QFN-16\" (property \"Reference\" \"U1\")"
                + " (pad \"1\" smd rect (net 1 \"RAIL\") (pintype \"power_in\"))))");
    RoutingJob job = board("RAIL", "SIG").dsnJob(null);
    job.kicadFootprintPages = KiCadFootprintPages.merge(live, file);
    assertEquals("/Live/", job.kicadFootprintPages.page("U1").sheetName());
    assertTrue(link(RfPlacementModel.build(job), "RAIL").supply);
  }

  @Test
  void capacitorsOnASupplyPlaneStillFollowTheirPin() {
    PlacementTestBoard board = board("VCC", "SIG");
    board.keepout = plane("VCC", 30000) + plane("SIG", 2000);
    RfPlacementModel model = RfPlacementModel.build(board.dsnJob(null));
    assertNull(link(model, "VCC"));
    assertNotNull(link(model, "SIG"), "A small local pour must not hide the connection");
    RfCircuitPlacement.addTerms(model);
    assertTrue(model.links.containsKey(part(model, "C1")));
  }

  @Test
  void smallPourOnAnotherLayerIsNoPlaneThere() {
    PlacementTestBoard board = board("VCC", "SIG");
    board.keepout = plane("GND", 30000) + plane("GND", 2000).replace("B.Cu", "F.Cu");
    RoutingJob job = board.dsnJob(null);
    RfPlacementModel model = RfPlacementModel.build(job);
    app.freerouting.rules.Net ground = job.board.rules.nets.get("GND", 1);
    assertTrue(model.roles.plane(ground));
    assertFalse(model.roles.planeOn(ground, 0));
    assertTrue(model.roles.planeOn(ground, 1));
  }

  @Test
  void routingRoomShrinksOnlyOnDenseBoards() {
    for (boolean dense : new boolean[] {false, true}) {
      PlacementTestBoard board = new PlacementTestBoard(dense ? 10 : 60, dense ? 10 : 60);
      for (int i = 0; i < 16; i++) {
        board.two("R" + i, 100 + 5 * i, 0, false, "N" + i, "N" + (i + 1));
      }
      RoutingJob job = board.dsnJob(null);
      job.routerSettings.rf.layoutSpacing = 2.0;
      double factor = RfPlacementModel.build(job).room.factor;
      if (dense) {
        assertTrue(factor < 2.0 && factor >= 0.5, "factor " + factor);
      } else {
        assertEquals(2.0, factor);
      }
    }
  }

  @Test
  void partsThatOnlyConnectOutwardFormNoGroup() {
    PlacementTestBoard board = new PlacementTestBoard(100, 60);
    board.part(
        "U1",
        20,
        30,
        false,
        new Pad("1", -2, -1, "A"),
        new Pad("2", -2, 1, "B"),
        new Pad("3", 2, -1, "C"));
    board.two("R1", 30, 30, false, "A", "B");
    board.two("R2", 35, 30, false, "C", "D");
    board.two("J1", 90, 30, true, "E", "F");
    board.two("R3", 80, 30, false, "E", "G");
    board.two("R4", 50, 10, false, "D", "H");
    board.two("R5", 50, 50, false, "G", "I");
    RoutingJob job = board.dsnJob(null);
    StringBuilder text = new StringBuilder("(kicad_pcb");
    for (PlacementTestBoard.Part part : board.parts) {
      String page = part.ref().equals("R4") || part.ref().equals("R5") ? "/" : "/one/";
      text.append("(footprint \"x\" (property \"Reference\" \"")
          .append(part.ref())
          .append("\") (path \"")
          .append(page)
          .append(part.ref())
          .append("\"))");
    }
    job.kicadFootprintPages = KiCadFootprintPages.parse(text.append(')').toString());
    RfPlacementModel model = RfPlacementModel.build(job);
    assertEquals(1, RfPagePlacement.groups(model).size());
    assertNull(part(model, "R4").group, "Parts that only connect outward form no group");
    assertEquals(part(model, "U1"), part(model, "R1").group.main);
  }

  @Test
  void footprintAndValueComeBeforeTheReference() {
    assertEquals(
        "connector", RfPartKind.of("X1", "Connector_PinHeader:PinHeader_1x04", "", 4, false));
    assertEquals("connector", RfPartKind.of("A1", "Lib:SMA_Edge", "", 5, false));
    assertEquals("diode", RfPartKind.of("D1", "Diode_SMD:D_SMA", "", 2, false));
    assertEquals("capacitor", RfPartKind.of("K1", "Lib:Thing", "100nF", 2, false));
    assertEquals("inductor", RfPartKind.of("Z1", "Lib:Thing", "4.7 uH", 2, false));
    assertEquals("resistor", RfPartKind.of("Z1", "Lib:Thing", "4k7", 2, false));
    assertEquals("ferrite", RfPartKind.of("FB1", "Inductor_SMD:L_0805", "220R", 2, false));
    assertEquals("ic", RfPartKind.of("A1", "Package_SO:SOIC-8", "", 8, false));
    assertEquals("ic", RfPartKind.of("M1", "Lib:Module", "", 6, true));
    assertEquals("connector", RfPartKind.of("J1", "Lib:12345", "", 3, false));
    assertTrue(RfPartKind.isThermistor("R5", "Resistor_SMD:R_0603", "10k NTC", ""));
    assertTrue(RfPartKind.isThermistor("TH1", "", "", ""));
    assertFalse(RfPartKind.isThermistor("R5", "Resistor_SMD:R_0603", "10k", ""));
    assertTrue(RfPartKind.isCan("A1", "RF_Shielding:Shield_20x20", ""));
    assertFalse(RfPartKind.isCan("L1", "Inductor_SMD:L_Shielded", ""));
  }
}
