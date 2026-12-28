package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class KiCadProjectDiffPairTest {

  @Test
  void parsesNetClassDiffPairDimensionsInMicrometres() {
    String json =
        """
        {
          "board": {
            "design_settings": {
              "rules": {
                "min_track_width": 0.1
              }
            }
          },
          "net_settings": {
            "classes": [
              {
                "name": "Default",
                "diff_pair_width": 0.15,
                "diff_pair_gap": 0.125,
                "diff_pair_via_gap": 0.25
              },
              {
                "name": "Z90_USB",
                "diff_pair_width": 0.182,
                "diff_pair_gap": 0.15,
                "diff_pair_via_gap": 0.0
              },
              {
                "name": "PowerOnly",
                "diff_pair_width": 0.0,
                "diff_pair_gap": 0.0,
                "diff_pair_via_gap": 0.0
              }
            ]
          }
        }
        """;

    KiCadProject project = KiCadProject.parse(json, "test.kicad_pro");
    assertEquals(2, project.diffPairRules().size());

    KiCadProject.NetClassDiffPairRule usb = project.diffPairRuleForClass("z90_usb");
    assertNotNull(usb);
    assertEquals(182.0, usb.diffPairWidthUm(), 1e-6);
    assertEquals(150.0, usb.diffPairGapUm(), 1e-6);
    assertNull(usb.diffPairViaGapUm());

    assertNull(project.diffPairRuleForClass("PowerOnly"));
    assertNull(project.diffPairRuleForClass("MissingClass"));
  }
}
