package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class KiCadFootprintLocksTest {

  @Test
  void readsLockedAndUnlockedFootprints() {
    String board =
        """
        (kicad_pcb
          (footprint "R"
            (locked yes)
            (property "Reference" "R1")
          )
          (footprint "C"
            (property "Reference" "C1")
          )
        )
        """;
    KiCadFootprintLocks locks = KiCadFootprintLocks.parse(board);
    assertEquals(Boolean.TRUE, locks.locked("R1"));
    assertEquals(Boolean.FALSE, locks.locked("C1"));
    assertEquals(null, locks.locked("U9"));
    assertTrue(locks.covers(List.of("R1", "C1")));
    assertFalse(locks.covers(List.of("R1", "U9")));
  }

  @Test
  void ignoresQuotedParenthesesAndLockedChildren() {
    String board =
        """
        (kicad_pcb
          (footprint "U" (descr "smiling :(") (property "Reference" "U1"))
          (footprint "U" (property "Reference" "U2") (fp_text user "x" (locked yes)))
          (gr_text "100" (locked yes))
        )
        """;
    KiCadFootprintLocks locks = KiCadFootprintLocks.parse(board);
    assertEquals(Boolean.FALSE, locks.locked("U1"));
    assertEquals(Boolean.FALSE, locks.locked("U2"));
  }

  @Test
  void readsFpTextReferenceWhenThePropertyIsMissing() {
    String board =
        """
        (kicad_pcb
          (footprint "C"
            (locked yes)
            (fp_text reference "C1" (at 0 0) (layer "F.SilkS"))
          )
        )
        """;
    KiCadFootprintLocks locks = KiCadFootprintLocks.parse(board);
    assertEquals(Boolean.TRUE, locks.locked("C1"));
  }

  @Test
  void jsonLocksAreUsedOnlyWhenEveryComponentReportsLocked() {
    KiCadFootprintLocks complete =
        KiCadFootprintLocks.fromJson(
            "{\"components\":[{\"reference\":\"J1\",\"locked\":true},"
                + "{\"reference\":\"C1\",\"locked\":false}]}");
    assertEquals(Boolean.TRUE, complete.locked("J1"));
    assertEquals(Boolean.FALSE, complete.locked("C1"));
    assertNull(
        KiCadFootprintLocks.fromJson(
            "{\"components\":[{\"reference\":\"C1\",\"position\":{\"x\":1,\"y\":2}}]}"));
  }
}
