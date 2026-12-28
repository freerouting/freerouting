package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.geometry.planar.*;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.NetMeanderConstraint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class MeanderGeneratorTest {

  @Nested
  @DisplayName("Meander Generation Tests")
  class GenerationTests {

    @Test
    void generatesAccordionMeanderAddingAccurateTraceLength() {
      // 10 mm horizontal segment: (0, 0) to (10000, 0)
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);
      double targetExtraLength = 2000.0; // 2 mm extra length

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(200.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, false);

      Point[] meanderPoints =
          MeanderGenerator.generateMeander(
              start, end, targetExtraLength, constraint, null, 1000.0, true);

      assertNotNull(meanderPoints);
      assertTrue(meanderPoints.length > 2);
      assertEquals(start, meanderPoints[0]);
      assertEquals(end, meanderPoints[meanderPoints.length - 1]);

      Polyline polyline = new Polyline(meanderPoints);
      assertTrue(polyline.isMultipleOf45Degree());
      double extraAdded = polyline.lengthApprox() - 10000.0;

      // Closed-loop refinement should match targetExtraLength closely without wild overshoot
      assertTrue(
          Math.abs(extraAdded - targetExtraLength) <= 40.0,
          "Expected extra length near 2000.0 but got " + extraAdded);
    }

    @Test
    void singleSidedMeanderOnlyExtendsToOneSide() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(300.0, 800.0, 600.0, CornerStyle.CHAMFER, 80.0, true);

      Point[] meanderPoints =
          MeanderGenerator.generateMeander(
              start, end, 1500.0, constraint, Direction.UP, 800.0, true);

      assertNotNull(meanderPoints);
      for (Point pt : meanderPoints) {
        IntPoint ip = (IntPoint) pt;
        assertTrue(ip.y >= 0, "Point y should be >= 0 but was " + ip.y);
      }
    }

    @Test
    void generatesMeanderOnDiagonalBaselineWithStrictFortyFiveDegreeCompliance() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 10000);
      double targetExtra = 2000.0;

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(200.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, false);

      Point[] meanderPoints =
          MeanderGenerator.generateMeander(start, end, targetExtra, constraint, null, 1000.0, true);

      assertNotNull(meanderPoints);
      Polyline polyline = new Polyline(meanderPoints);
      assertTrue(
          polyline.isMultipleOf45Degree(), "Every segment must strictly satisfy 45-degree rule");
      assertTrue(polyline.lengthApprox() > 14142.0);
    }

    @Test
    void generatesSkewBumpForDifferentialPairEqualization() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(6000, 0);
      double skewDeficit = 500.0;

      NetMeanderConstraint preset =
          NetMeanderConstraint.createDefaultPreset(MeanderPatternType.DIFF_PAIR_SKEW, 1000.0);

      Point[] bumpPoints =
          MeanderGenerator.generateSkewBump(
              start, end, skewDeficit, preset, Direction.UP, 1000.0, true);

      assertNotNull(bumpPoints);
      assertEquals(start, bumpPoints[0]);
      assertEquals(end, bumpPoints[bumpPoints.length - 1]);

      Polyline polyline = new Polyline(bumpPoints);
      double extraAdded = polyline.lengthApprox() - 6000.0;
      assertTrue(extraAdded > 0.0);
      assertTrue(
          Math.abs(extraAdded - skewDeficit) <= 30.0,
          "Expected skew bump near 500.0 but got " + extraAdded);
    }

    @Test
    void smallDeficitDoesNotOvershootDueToMinAmplitude() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);
      double smallTarget = 60.0;

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(300.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, true);

      Point[] points =
          MeanderGenerator.generateMeander(
              start, end, smallTarget, constraint, Direction.UP, 1000.0, true);

      assertNotNull(points, "Meander for small deficit must be generated");
      Polyline polyline = new Polyline(points);
      double extraAdded = polyline.lengthApprox() - 10000.0;

      assertTrue(
          extraAdded >= 45.0 && extraAdded <= 70.0,
          "Extra length added should be close to 60 but was " + extraAdded);
    }

    @Test
    void tightClearancePermitsSmallDeficitWhenBelowMinAmplitude() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);
      double smallTarget = 50.0;

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(400.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, true);

      Point[] points =
          MeanderGenerator.generateMeander(
              start, end, smallTarget, constraint, Direction.UP, 150.0, true);

      assertNotNull(
          points, "Small deficit (~25 amp) must fit inside 150 clearance even when minAmp=400");
    }

    @Test
    void worksAcrossHighAndLowBoardResolutions() {
      // High-resolution board (e.g., 1 nm resolution -> 10 mm = 10,000,000 units)
      Point nmStart = new IntPoint(0, 0);
      Point nmEnd = new IntPoint(10_000_000, 0);
      NetMeanderConstraint nmConstraint =
          new NetMeanderConstraint(
              200_000.0, 1_000_000.0, 600_000.0, CornerStyle.CHAMFER, 80.0, false);

      Point[] nmPoints =
          MeanderGenerator.generateMeander(
              nmStart,
              nmEnd,
              2_000_000.0,
              nmConstraint,
              null,
              1_000_000.0,
              true,
              450_000.0,
              20_000.0);
      assertNotNull(nmPoints);
      double nmExtra = new Polyline(nmPoints).lengthApprox() - 10_000_000.0;
      assertTrue(
          Math.abs(nmExtra - 2_000_000.0) <= 5_000.0,
          "High-resolution grid should refine to sub-percent precision, got " + nmExtra);

      // Coarse board with unconstrained rule values (no 600.0 hardcoded blowup)
      Point coarseStart = new IntPoint(0, 0);
      Point coarseEnd = new IntPoint(500, 0);
      Point[] coarsePoints =
          MeanderGenerator.generateMeander(
              coarseStart, coarseEnd, 60.0, NetMeanderConstraint.UNCONSTRAINED, null, 80.0, true);
      assertNotNull(coarsePoints, "Proportional unconstrained defaults must work on coarse grids");
    }

    @Test
    void enforcesMinimumCenterSpacingFloor() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);
      // Constraint asks for spacing 200, but 3W same-net spacing floor is 900
      NetMeanderConstraint narrowConstraint =
          new NetMeanderConstraint(200.0, 1200.0, 200.0, CornerStyle.CHAMFER, 0.0, true);

      Point[] points =
          MeanderGenerator.generateMeander(
              start, end, 1500.0, narrowConstraint, Direction.UP, 1200.0, true, 900.0, 20.0);

      assertNotNull(points);
      int foundSpacing = -1;
      for (int i = 0; i < points.length - 1; i++) {
        IntPoint p1 = (IntPoint) points[i];
        IntPoint p2 = (IntPoint) points[i + 1];
        if (p1.y > 0 && p2.y > 0 && p1.y == p2.y) {
          foundSpacing = Math.abs(p2.x - p1.x);
          break;
        }
      }
      assertEquals(900, foundSpacing, "Enforced minimum center spacing floor must widen leg pitch");
    }
  }

  @Nested
  @DisplayName("Edge Cases & Bounds")
  class EdgeCaseTests {

    @Test
    void returnsNullWhenSegmentIsTooShort() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(1000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(200.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, false);

      Point[] result =
          MeanderGenerator.generateMeander(start, end, 500.0, constraint, null, 1000.0, true);

      assertNull(result);
    }

    @Test
    void preservesConfiguredWideSpacingWithoutShrinking() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(500.0, 2000.0, 2000.0, CornerStyle.CHAMFER, 0.0, true);

      Point[] result =
          MeanderGenerator.generateMeander(
              start, end, 1500.0, constraint, Direction.UP, 2000.0, true);

      assertNotNull(result, "Meander should fit in 10000 unit segment with 2000 spacing");
      int foundSpacing = -1;
      for (int i = 0; i < result.length - 1; i++) {
        IntPoint p1 = (IntPoint) result[i];
        IntPoint p2 = (IntPoint) result[i + 1];
        if (p1.y > 0 && p2.y > 0 && p1.y == p2.y) {
          foundSpacing = Math.abs(p2.x - p1.x);
          break;
        }
      }
      assertEquals(
          2000, foundSpacing, "Meander leg spacing must strictly equal user-configured 2000 units");
    }

    @Test
    void returnsNullRatherThanCrushingSpacingWhenSegmentTooShortForSpacing() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(4000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(500.0, 2000.0, 2000.0, CornerStyle.CHAMFER, 0.0, true);

      Point[] result =
          MeanderGenerator.generateMeander(
              start, end, 1000.0, constraint, Direction.UP, 2000.0, true);

      assertNull(
          result,
          "Must return null instead of shrinking 2000 spacing down to fit into 4000 segment");
    }

    @Test
    void returnsNullWhenExtraLengthIsZeroOrNegative() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(200.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, false);

      assertNull(MeanderGenerator.generateMeander(start, end, 0.0, constraint, null, 1000.0, true));
      assertNull(
          MeanderGenerator.generateMeander(start, end, -500.0, constraint, null, 1000.0, true));
    }

    @Test
    void returnsNullWhenAvailableClearanceIsLessThanMinAmplitude() {
      Point start = new IntPoint(0, 0);
      Point end = new IntPoint(10000, 0);

      NetMeanderConstraint constraint =
          new NetMeanderConstraint(400.0, 1000.0, 600.0, CornerStyle.CHAMFER, 80.0, false);

      Point[] result =
          MeanderGenerator.generateMeander(start, end, 1000.0, constraint, null, 200.0, true);

      assertNull(result);
    }

    @Test
    void returnsNullOnDegenerateOrNullInputs() {
      Point p = new IntPoint(0, 0);
      NetMeanderConstraint constraint = NetMeanderConstraint.UNCONSTRAINED;

      assertNull(MeanderGenerator.generateMeander(null, p, 1000.0, constraint, null, 0, true));
      assertNull(MeanderGenerator.generateMeander(p, null, 1000.0, constraint, null, 0, true));
      assertNull(MeanderGenerator.generateMeander(p, p, 1000.0, constraint, null, 0, true));
      assertNull(
          MeanderGenerator.generateMeander(p, new IntPoint(1000, 0), 1000.0, null, null, 0, true));
    }
  }
}
