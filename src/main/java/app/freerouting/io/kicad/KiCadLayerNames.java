package app.freerouting.io.kicad;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Copper layer names of a KiCad board. KiCad 5 writes the name the user gave. KiCad 6 and later
 * write the fixed name ({@code F.Cu}) and, when the layer was renamed, the user name after it. The
 * Specctra design uses the user name. Items in the board file and in a {@code .kicad_dru} file may
 * use either name.
 */
public final class KiCadLayerNames {

  /** One copper layer: the fixed name and the name the board and the design use. */
  public record Entry(String canonicalName, String boardName) {}

  private static final KiCadLayerNames EMPTY = new KiCadLayerNames(List.of());

  private final List<Entry> copperLayers;

  private KiCadLayerNames(List<Entry> copperLayers) {
    this.copperLayers = List.copyOf(copperLayers);
  }

  /** No layer table. Names are compared as written. */
  public static KiCadLayerNames empty() {
    return EMPTY;
  }

  /** Reads the copper layers of the {@code (layers ...)} section, front to back. */
  public static KiCadLayerNames parse(String pcbText) {
    if (pcbText == null || pcbText.isEmpty()) {
      return EMPTY;
    }
    int start = findLayersStart(pcbText);
    if (start < 0) {
      return EMPTY;
    }
    List<Entry> copper = new ArrayList<>();
    int pos = start + 1;
    pos = skipAtom(pcbText, pos); // layers
    while (pos < pcbText.length()) {
      pos = skipSpace(pcbText, pos);
      if (pos >= pcbText.length() || pcbText.charAt(pos) == ')') {
        break;
      }
      if (pcbText.charAt(pos) != '(') {
        pos = skipAtom(pcbText, pos);
        continue;
      }
      int end = endOfList(pcbText, pos);
      if (end < 0) {
        break;
      }
      List<String> atoms = atomsOf(pcbText, pos, end);
      if (atoms.size() >= 3 && isCopperType(atoms.get(2))) {
        String canonical = atoms.get(1);
        String boardName = atoms.size() >= 4 && !atoms.get(3).isBlank() ? atoms.get(3) : canonical;
        copper.add(new Entry(canonical, boardName));
      }
      pos = end + 1;
    }
    return copper.isEmpty() ? EMPTY : new KiCadLayerNames(copper);
  }

  /** Copper layers from front to back. */
  public List<Entry> copperLayers() {
    return copperLayers;
  }

  /**
   * The name the design uses for a name written in the board or rule file. KiCad 6 and later write
   * the fixed name on items, so a fixed name wins when a user name on another layer is the same
   * text.
   */
  public String boardName(String written) {
    if (written == null) {
      return null;
    }
    Entry matched = match(written);
    return matched == null ? written : matched.boardName();
  }

  /** The fixed name of a copper layer, or null if the table does not know the name. */
  public String canonicalName(String written) {
    Entry matched = match(written);
    return matched == null ? null : matched.canonicalName();
  }

  /**
   * The design layer name. A name from the design is already the user name, so that form is
   * accepted first. A name written in the board file is mapped with {@link #boardName(String)}.
   */
  private String designName(String name) {
    if (name == null) {
      return null;
    }
    for (Entry entry : copperLayers) {
      if (name.equals(entry.boardName())) {
        return entry.boardName();
      }
    }
    return boardName(name);
  }

  /** Fixed names are matched before user names, so {@code B.Cu} stays the back copper layer. */
  private Entry match(String written) {
    if (written == null) {
      return null;
    }
    for (Entry entry : copperLayers) {
      if (written.equals(entry.canonicalName())) {
        return entry;
      }
    }
    for (Entry entry : copperLayers) {
      if (written.equals(entry.boardName())) {
        return entry;
      }
    }
    return null;
  }

  /**
   * Whether a layer list written in the board file covers the design layer {@code boardLayerName}.
   * Wildcards are resolved against this table, so a renamed outer layer still matches {@code *.Cu}
   * and {@code F&B.Cu}.
   */
  public boolean matches(List<String> writtenLayers, String boardLayerName) {
    if (writtenLayers == null || boardLayerName == null) {
      return false;
    }
    String requested = designName(boardLayerName);
    for (String written : writtenLayers) {
      if (boardName(written).equals(requested)) {
        return true;
      }
      if ("*.Cu".equals(written) && isCopperBoardName(requested)) {
        return true;
      }
      if ("F&B.Cu".equals(written) && isOuterBoardName(requested)) {
        return true;
      }
      if ("*.Cu".equals(written) && copperLayers.isEmpty() && boardLayerName.endsWith(".Cu")) {
        return true;
      }
      if ("F&B.Cu".equals(written)
          && copperLayers.isEmpty()
          && ("F.Cu".equals(boardLayerName) || "B.Cu".equals(boardLayerName))) {
        return true;
      }
    }
    return false;
  }

  /** Adds the design layer names to a map keyed by the fixed stackup names. */
  public Map<String, Double> withBoardNames(Map<String, Double> heightsByName) {
    Map<String, Double> result = new LinkedHashMap<>(heightsByName);
    for (Entry entry : copperLayers) {
      Double z = heightsByName.get(entry.canonicalName());
      if (z != null) {
        // The design layer name is the user name. When that user name is another layer's
        // fixed name, the design key must still receive this layer's height.
        result.put(entry.boardName(), z);
      }
    }
    return result;
  }

  private boolean isCopperBoardName(String boardLayerName) {
    if (copperLayers.isEmpty()) {
      return boardLayerName.endsWith(".Cu");
    }
    for (Entry entry : copperLayers) {
      if (boardLayerName.equals(entry.boardName())
          || boardLayerName.equals(entry.canonicalName())) {
        return true;
      }
    }
    return false;
  }

  private boolean isOuterBoardName(String boardLayerName) {
    if (copperLayers.isEmpty()) {
      return "F.Cu".equals(boardLayerName) || "B.Cu".equals(boardLayerName);
    }
    Entry first = copperLayers.getFirst();
    Entry last = copperLayers.getLast();
    return boardLayerName.equals(first.boardName())
        || boardLayerName.equals(first.canonicalName())
        || boardLayerName.equals(last.boardName())
        || boardLayerName.equals(last.canonicalName());
  }

  private static boolean isCopperType(String type) {
    return "signal".equals(type)
        || "power".equals(type)
        || "mixed".equals(type)
        || "jumper".equals(type);
  }

  private static int findLayersStart(String text) {
    boolean inString = false;
    for (int i = 0; i < text.length() - 7; i++) {
      char c = text.charAt(i);
      if (inString) {
        if (c == '\\') {
          i++;
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      if (c == '"') {
        inString = true;
      } else if (c == '(' && text.startsWith("layers", i + 1)) {
        char after = text.charAt(i + 7);
        if (Character.isWhitespace(after) || after == ')') {
          return i;
        }
      }
    }
    return -1;
  }

  private static int skipSpace(String text, int pos) {
    while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
      pos++;
    }
    return pos;
  }

  private static int skipAtom(String text, int pos) {
    pos = skipSpace(text, pos);
    if (pos < text.length() && text.charAt(pos) == '"') {
      pos++;
      while (pos < text.length() && text.charAt(pos) != '"') {
        if (text.charAt(pos) == '\\' && pos + 1 < text.length()) {
          pos++;
        }
        pos++;
      }
      return pos < text.length() ? pos + 1 : pos;
    }
    while (pos < text.length()) {
      char c = text.charAt(pos);
      if (Character.isWhitespace(c) || c == '(' || c == ')') {
        break;
      }
      pos++;
    }
    return pos;
  }

  private static int endOfList(String text, int start) {
    int depth = 0;
    boolean inString = false;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (inString) {
        if (c == '\\') {
          i++;
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      if (c == '"') {
        inString = true;
      } else if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0) {
          return i;
        }
      }
    }
    return -1;
  }

  private static List<String> atomsOf(String text, int start, int end) {
    List<String> atoms = new ArrayList<>();
    int pos = start + 1;
    while (pos < end) {
      pos = skipSpace(text, pos);
      if (pos >= end || text.charAt(pos) == ')') {
        break;
      }
      if (text.charAt(pos) == '(') {
        int nested = endOfList(text, pos);
        pos = nested < 0 ? end : nested + 1;
        continue;
      }
      int next = skipAtom(text, pos);
      String atom = text.substring(pos, next).trim();
      if (atom.startsWith("\"") && atom.endsWith("\"") && atom.length() >= 2) {
        atom = atom.substring(1, atom.length() - 1);
      }
      atoms.add(atom);
      pos = next;
    }
    return atoms;
  }
}
