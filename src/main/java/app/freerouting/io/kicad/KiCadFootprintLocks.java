package app.freerouting.io.kicad;

import app.freerouting.util.gson.GsonProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Footprint lock state read from a {@code .kicad_pcb} file. KiCad 10 writes locks for traces and
 * vias into the Specctra design, but it does not write footprint locks there.
 */
public final class KiCadFootprintLocks {

  private static final Pattern FOOTPRINT = Pattern.compile("\\(footprint\\b");
  private static final Pattern REFERENCE =
      Pattern.compile("\\(property\\s+\"Reference\"\\s+\"([^\"]+)\"");
  private static final Pattern FP_TEXT_REFERENCE =
      Pattern.compile("\\(fp_text\\s+reference\\s+\"([^\"]+)\"");
  private static final Pattern LOCKED = Pattern.compile("\\(locked(?:\\s+yes)?\\)");

  private final Map<String, Boolean> lockedByReference;

  private KiCadFootprintLocks(Map<String, Boolean> lockedByReference) {
    this.lockedByReference = Map.copyOf(lockedByReference);
  }

  /** Reads footprint locks from a board file. */
  public static KiCadFootprintLocks read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8));
  }

  /** Parses footprint locks from board text. */
  public static KiCadFootprintLocks parse(String text) {
    Map<String, Boolean> locks = new LinkedHashMap<>();
    Matcher starts = FOOTPRINT.matcher(text);
    while (starts.find()) {
      int start = starts.start();
      int end = matchingEnd(text, start);
      if (end < 0) {
        break;
      }
      String block = text.substring(start, end);
      String reference = referenceOf(block);
      if (reference == null) {
        continue;
      }
      locks.put(reference, isLocked(block));
      starts.region(end, text.length());
    }
    return new KiCadFootprintLocks(locks);
  }

  /**
   * Reads lock state from KiCad JSON. Returns {@code null} unless every component reports {@code
   * locked}. A complete JSON lock map is the live plugin state and can replace a sidecar board
   * file.
   */
  public static KiCadFootprintLocks fromJson(byte[] json) {
    if (json == null || json.length == 0) {
      return null;
    }
    return fromJson(new String(json, StandardCharsets.UTF_8));
  }

  /** Same as {@link #fromJson(byte[])} for a JSON string. */
  public static KiCadFootprintLocks fromJson(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    KiCadBoardJson board = GsonProvider.GSON.fromJson(json, KiCadBoardJson.class);
    if (board == null || board.components == null || board.components.isEmpty()) {
      return null;
    }
    Map<String, Boolean> locks = new LinkedHashMap<>();
    for (KiCadBoardJson.ComponentJson component : board.components) {
      if (component == null || component.reference == null || component.locked == null) {
        return null;
      }
      locks.put(component.reference, component.locked);
    }
    return locks.isEmpty() ? null : new KiCadFootprintLocks(locks);
  }

  /** Returns the lock state, or {@code null} when the reference was not in the file. */
  public Boolean locked(String reference) {
    return lockedByReference.get(reference);
  }

  /** Returns {@code true} when every named footprint was found. */
  public boolean covers(Iterable<String> references) {
    for (String reference : references) {
      if (!lockedByReference.containsKey(reference)) {
        return false;
      }
    }
    return !lockedByReference.isEmpty();
  }

  private static String referenceOf(String block) {
    Matcher property = REFERENCE.matcher(block);
    if (property.find()) {
      return property.group(1);
    }
    Matcher text = FP_TEXT_REFERENCE.matcher(block);
    return text.find() ? text.group(1) : null;
  }

  /** Only a lock on the footprint itself counts, not one on a text or shape inside it. */
  private static boolean isLocked(String block) {
    Matcher lock = LOCKED.matcher(block);
    if (!lock.find()) {
      return false;
    }
    int i = 1;
    while (i < block.length()) {
      char c = block.charAt(i);
      if (c == '"') {
        i++;
        while (i < block.length() && block.charAt(i) != '"') {
          i += block.charAt(i) == '\\' ? 2 : 1;
        }
      } else if (c == '(') {
        if (lock.region(i, block.length()).lookingAt()) {
          return true;
        }
        int end = matchingEnd(block, i);
        if (end < 0) {
          return false;
        }
        i = end;
        continue;
      }
      i++;
    }
    return false;
  }

  private static int matchingEnd(String text, int start) {
    int depth = 0;
    boolean quoted = false;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        // Parentheses inside quoted text do not open or close a block.
        if (c == '\\') {
          i++;
        } else if (c == '"') {
          quoted = false;
        }
      } else if (c == '"') {
        quoted = true;
      } else if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0) {
          return i + 1;
        }
      }
    }
    return -1;
  }
}
