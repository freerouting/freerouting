package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic checks for the measured RF-chain inputs. */
class RfChainMeasurementTest {

  @Test
  void splittingAStraightTraceDoesNotChangeTheScoringMeasurement() {
    RfMeasuredGeometry.Board board = sampleBoard(false);
    RfMeasuredGeometry.Board split = sampleBoard(true);
    RfChainMeasurement.Result first = RfChainMeasurement.measureForScoring(board, "J1.1", "J2.1");
    RfChainMeasurement.Result second = RfChainMeasurement.measureForScoring(split, "J1.1", "J2.1");
    assertEquals(true, first.ok());
    for (String key : RfChainMeasurement.INPUT_KEYS) {
      Double left = first.inputs().get(key);
      Double right = second.inputs().get(key);
      if (left == null || right == null) {
        assertNull(left, key);
        assertNull(right, key);
      } else if (key.endsWith("_count")
          || key.equals("bend_count")
          || key.equals("n_signal_vias")
          || key.equals("series_hop_count")
          || key.equals("path_connected")
          || key.equals("stub_count")) {
        assertEquals(left, right, 0.0, key);
      } else if (key.contains("ohm")) {
        assertEquals(left, right, 0.01, key);
      } else {
        assertEquals(left, right, 0.001, key);
      }
    }
  }

  @Test
  void splittingAStraightTraceDoesNotChangeMeasuredValues() {
    RfMeasuredGeometry.Board board = sampleBoard(false);
    RfMeasuredGeometry.Board split = sampleBoard(true);
    RfChainMeasurement.Result first = RfChainMeasurement.measure(board, "J1.1", "J2.1");
    RfChainMeasurement.Result second = RfChainMeasurement.measure(split, "J1.1", "J2.1");
    assertEquals(true, first.ok());
    for (String key : RfChainMeasurement.INPUT_KEYS) {
      Double left = first.inputs().get(key);
      Double right = second.inputs().get(key);
      if (left == null || right == null) {
        assertNull(left, key);
        assertNull(right, key);
      } else if (key.equals("stub_count")
          || key.equals("return_via_mean_mm")
          || key.equals("ground_gap_mean_mm")
          || key.equals("ground_gap_min_mm")
          || key.equals("width_mean_mm")
          || key.equals("z0_mean_ohm")
          || key.equals("z0_std_ohm")) {
        // These definitions sample or average every stored segment.
        continue;
      } else if (key.endsWith("_count")
          || key.equals("bend_count")
          || key.equals("n_signal_vias")
          || key.equals("series_hop_count")
          || key.equals("path_connected")) {
        assertEquals(left, right, 0.0, key);
      } else if (key.contains("ohm")) {
        assertEquals(left, right, 0.01, key);
      } else {
        assertEquals(left, right, 0.001, key);
      }
    }
  }

  @Test
  void aNinetyDegreeCornerAndTheSideBranchAreMeasuredSeparatelyFromTheStub() {
    RfMeasuredGeometry.Board board = sampleBoard(false);
    assertEquals(2, RfChainMeasurement.sharpCornerCount(board, "J1.1", "J2.1"));
    double side = RfChainMeasurement.sideBranchLengthMm(board, "J1.1", "J2.1");
    assertTrue(side > 1.3 && side < 1.4, "side=" + side);
    RfChainMeasurement.Result measured =
        RfChainMeasurement.measureForScoring(board, "J1.1", "J2.1");
    assertEquals(1.5, measured.inputs().get("stub_length_total_mm"), 1.0e-9);
  }

  @Test
  void missingGroundViaDistanceStaysMissing() {
    RfMeasuredGeometry.Board board = sampleBoard(false);
    List<RfMeasuredGeometry.Via> vias = List.of();
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    List<RfMeasuredGeometry.Footprint> footprints = new ArrayList<>();
    for (RfMeasuredGeometry.Footprint footprint : board.footprints()) {
      List<RfMeasuredGeometry.Pad> kept = new ArrayList<>();
      for (RfMeasuredGeometry.Pad pad : footprint.pads()) {
        if (!"GND".equals(pad.net())) {
          kept.add(pad);
          pads.add(pad);
        }
      }
      footprints.add(new RfMeasuredGeometry.Footprint(footprint.ref(), kept));
    }
    RfMeasuredGeometry.Board empty =
        new RfMeasuredGeometry.Board(
            pads, footprints, board.tracks(), vias, List.of(), board.stackup());
    RfChainMeasurement.Result result = RfChainMeasurement.measure(empty, "J1.1", "J2.1");
    assertNotNull(result.inputs().get("return_via_count"));
    assertEquals(0.0, result.inputs().get("return_via_count"));
    assertNull(result.inputs().get("return_via_min_mm"));
    assertNull(result.inputs().get("ground_gap_min_mm"));
  }

  private static RfMeasuredGeometry.Board sampleBoard(boolean split) {
    List<RfMeasuredGeometry.Pad> j1 =
        List.of(
            new RfMeasuredGeometry.Pad("J1", "1", "RF", 0.0, 0.0, 1.0, 1.0),
            new RfMeasuredGeometry.Pad("J1", "2", "GND", 0.0, -1.5, 1.0, 1.0));
    List<RfMeasuredGeometry.Pad> j2 =
        List.of(new RfMeasuredGeometry.Pad("J2", "1", "RF", 10.0, 2.0, 1.0, 1.0));
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    pads.addAll(j1);
    pads.addAll(j2);
    List<RfMeasuredGeometry.Track> tracks = new ArrayList<>();
    addTrack(tracks, 0.0, 0.0, 5.0, 0.0, 0.3, split);
    addTrack(tracks, 5.0, 0.0, 5.0, 2.0, 0.3, split);
    addTrack(tracks, 5.0, 2.0, 10.0, 2.0, 0.3, split);
    addTrack(tracks, 5.0, 0.0, 5.0, -1.5, 0.2, split);
    return new RfMeasuredGeometry.Board(
        pads,
        List.of(
            new RfMeasuredGeometry.Footprint("J1", j1), new RfMeasuredGeometry.Footprint("J2", j2)),
        tracks,
        List.of(new RfMeasuredGeometry.Via(1.0, 0.8, 0.6, "GND")),
        List.of(),
        new RfMeasuredGeometry.Stackup("simulation", 0.635, 3.66, 0.035));
  }

  private static void addTrack(
      List<RfMeasuredGeometry.Track> tracks,
      double x1,
      double y1,
      double x2,
      double y2,
      double width,
      boolean split) {
    if (!split) {
      tracks.add(new RfMeasuredGeometry.Track(x1, y1, null, null, x2, y2, width, "F.Cu", "RF"));
      return;
    }
    double mx = 0.5 * (x1 + x2);
    double my = 0.5 * (y1 + y2);
    tracks.add(new RfMeasuredGeometry.Track(x1, y1, null, null, mx, my, width, "F.Cu", "RF"));
    tracks.add(new RfMeasuredGeometry.Track(x2, y2, null, null, mx, my, width, "F.Cu", "RF"));
  }
}
