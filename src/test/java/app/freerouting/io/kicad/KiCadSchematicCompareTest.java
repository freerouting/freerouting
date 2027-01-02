package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KiCadSchematicCompareTest {

  @TempDir Path directory;

  @Test
  void hierarchicalLabelsAndMissingPartsAreReported() throws Exception {
    Files.writeString(
        directory.resolve("root.kicad_sch"),
        """
        (kicad_sch
          (sheet
            (property "Sheetname" "Child")
            (property "Sheetfile" "child.kicad_sch")
            (pin "HIER" input)
          )
          (hierarchical_label "HIER")
        )
        """);
    Files.writeString(
        directory.resolve("child.kicad_sch"),
        """
        (kicad_sch
          (hierarchical_label "HIER")
          (symbol (property "Reference" "U2"))
          (symbol (property "Reference" "R2"))
        )
        """);
    String board =
        """
        (kicad_pcb
          (footprint "U"
            (property "Reference" "U2")
            (path "/root/child/u2")
            (sheetname "/Child/")
            (sheetfile "child.kicad_sch")
          )
          (footprint "R"
            (property "Reference" "R9")
            (path "/root/r9")
            (sheetname "/Root/")
            (sheetfile "root.kicad_sch")
          )
        )
        """;
    List<KiCadSchematicCompare.Warning> warnings =
        KiCadSchematicCompare.compare(directory, KiCadFootprintPages.parse(board));
    assertTrue(warnings.stream().anyMatch(w -> w.message().contains("R2")));
    assertTrue(warnings.stream().anyMatch(w -> w.message().contains("R9")));
    assertTrue(KiCadSchematicCompare.labels(directory).contains("HIER"));
  }

  @Test
  void globalLabelsAreCollectedWhenTheSchematicHasNoHierarchicalLabels() throws Exception {
    Files.writeString(
        directory.resolve("radio.kicad_sch"),
        """
        (kicad_sch
          (lib_symbols (symbol "Device:C" (property "Reference" "C") (property "Value" "(x")))
          (global_label "RF-antenna")
          (symbol (property "Reference" "U3"))
        )
        """);
    String board =
        """
        (kicad_pcb
          (footprint "U"
            (property "Reference" "U3")
            (path "/filters/u3")
            (sheetname "/Filters/")
            (sheetfile "radio.kicad_sch")
          )
        )
        """;
    List<KiCadSchematicCompare.Warning> warnings =
        KiCadSchematicCompare.compare(directory, KiCadFootprintPages.parse(board));
    assertTrue(warnings.isEmpty(), warnings.toString());
    assertTrue(KiCadSchematicCompare.labels(directory).contains("RF-antenna"));
  }
}
