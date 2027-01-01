package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class KiCadFootprintPagesTest {

  @Test
  void pageInstanceUsesPathNotOnlyTheSheetFile() {
    String board =
        """
        (kicad_pcb
          (footprint "U"
            (property "Reference" "U1")
            (path "/inst-1/u1")
            (sheetname "/Amp/")
            (sheetfile "amp.kicad_sch")
          )
          (footprint "U"
            (property "Reference" "U2")
            (path "/inst-2/u2")
            (sheetname "/Amp/")
            (sheetfile "amp.kicad_sch")
          )
        )
        """;
    KiCadFootprintPages pages = KiCadFootprintPages.parse(board);
    assertEquals("/inst-1", pages.page("U1").instance());
    assertEquals("/inst-2", pages.page("U2").instance());
    assertNotEquals(pages.page("U1").instance(), pages.page("U2").instance());
    assertEquals("", pages.page("U1").parentInstance());
    assertEquals(2, pages.instances().size());
  }

  @Test
  void jsonPagesArePreferredWhenThePluginSendsThem() {
    KiCadFootprintPages pages =
        KiCadFootprintPages.fromJson(
            "{\"components\":[{\"reference\":\"U3\",\"path\":\"/sheet/u3\","
                + "\"sheetName\":\"/Filters/\",\"sheetFile\":\"swrfilters.kicad_sch\"}]}");
    assertNotNull(pages);
    assertEquals("/sheet", pages.page("U3").instance());
    assertEquals("swrfilters.kicad_sch", pages.page("U3").sheetFile());
    assertNull(KiCadFootprintPages.fromJson("{\"components\":[{\"reference\":\"R1\"}]}"));
  }

  @Test
  void readsFpTextReferenceWhenThePropertyIsMissing() {
    String board =
        """
        (kicad_pcb
          (footprint "C"
            (fp_text reference "C1" (at 0 0) (layer "F.SilkS"))
            (path "/sheet/c1")
            (sheetname "/Amp/")
            (sheetfile "amp.kicad_sch")
          )
        )
        """;
    KiCadFootprintPages pages = KiCadFootprintPages.parse(board);
    assertEquals("/sheet", pages.page("C1").instance());
    assertEquals("amp.kicad_sch", pages.page("C1").sheetFile());
  }

  @Test
  void partsOnTheRootSheetShareOnePage() {
    String board =
        """
        (kicad_pcb
          (footprint "C" (property "Reference" "C1") (path "/c1"))
          (footprint "C" (property "Reference" "C2") (path "/c2"))
        )
        """;
    KiCadFootprintPages pages = KiCadFootprintPages.parse(board);
    assertEquals("/", pages.page("C1").instance());
    assertEquals(1, pages.instances().size());
  }
}
