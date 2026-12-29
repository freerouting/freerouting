package app.freerouting.io.kicad;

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
      Matcher reference = REFERENCE.matcher(block);
      if (!reference.find()) {
        continue;
      }
      locks.put(reference.group(1), LOCKED.matcher(block).find());
      starts.region(end, text.length());
    }
    return new KiCadFootprintLocks(locks);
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

  private static int matchingEnd(String text, int start) {
    int depth = 0;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '(') {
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
