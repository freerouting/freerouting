package app.freerouting.io.kicad;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only comparison of KiCad schematic symbols and board footprints. Hierarchical, global and
 * local labels and sheet pins are treated as nets. The schematic and the board page data are never
 * changed.
 */
public final class KiCadSchematicCompare {

  private static final Pattern REFERENCE =
      Pattern.compile("\\(property\\s+\"Reference\"\\s+\"([^\"]+)\"");
  private static final Pattern SHEET_FILE =
      Pattern.compile("\\(property\\s+\"Sheetfile\"\\s+\"([^\"]+)\"");
  private static final Pattern SHEET_NAME =
      Pattern.compile("\\(property\\s+\"Sheetname\"\\s+\"([^\"]+)\"");
  private static final Pattern UUID = Pattern.compile("\\(uuid\\s+\"?([^\"\\s)]+)\"?\\)");
  private static final Pattern HIER = Pattern.compile("\\(hierarchical_label\\s+\"([^\"]+)\"");
  private static final Pattern GLOBAL = Pattern.compile("\\(global_label\\s+\"([^\"]+)\"");
  private static final Pattern LOCAL = Pattern.compile("\\(label\\s+\"([^\"]+)\"");
  private static final Pattern SHEET_PIN = Pattern.compile("\\(pin\\s+\"([^\"]+)\"");

  /** One warning that belongs in the plugin window. */
  public record Warning(String message) {}

  private KiCadSchematicCompare() {}

  /**
   * Compares schematic files in {@code directory} with {@code pages}. Returns an empty list when no
   * schematic file is present.
   */
  public static List<Warning> compare(Path directory, KiCadFootprintPages pages) {
    if (directory == null || !Files.isDirectory(directory) || pages == null) {
      return List.of();
    }
    Map<String, SchematicPart> schematic = new LinkedHashMap<>();
    Set<String> labels = new LinkedHashSet<>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.kicad_sch")) {
      for (Path file : stream) {
        readSchematic(file, schematic, labels);
      }
    } catch (IOException e) {
      return List.of(new Warning("Could not read the schematic files: " + e.getMessage()));
    }
    if (schematic.isEmpty() && labels.isEmpty()) {
      return List.of();
    }
    List<Warning> warnings = new ArrayList<>();
    Set<String> boardRefs = new LinkedHashSet<>();
    for (KiCadFootprintPages.Page page : pages.pages()) {
      boardRefs.add(page.reference());
      SchematicPart part = schematic.get(page.reference());
      if (part == null && isPlacedReference(page.reference())) {
        warnings.add(new Warning(page.reference() + " is on the board but not on the schematic."));
      } else if (part != null
          && page.sheetFile() != null
          && !page.sheetFile().isBlank()
          && part.sheetFile != null
          && !part.sheetFile.isBlank()
          && !page.sheetFile().equals(part.sheetFile)) {
        warnings.add(
            new Warning(
                page.reference()
                    + " is on board page "
                    + page.sheetFile()
                    + " but the schematic has it on "
                    + part.sheetFile
                    + "."));
      } else if (part != null
          && page.sheetName() != null
          && !page.sheetName().isBlank()
          && part.sheetName != null
          && !part.sheetName.isBlank()
          && !normalize(page.sheetName()).equals(normalize(part.sheetName))) {
        warnings.add(
            new Warning(
                page.reference()
                    + " is on board page "
                    + page.sheetName()
                    + " but the schematic has it on "
                    + part.sheetName
                    + "."));
      }
    }
    for (SchematicPart part : schematic.values()) {
      if (isPlacedReference(part.reference) && !boardRefs.contains(part.reference)) {
        warnings.add(new Warning(part.reference + " is on the schematic but not on the board."));
      }
    }
    return warnings;
  }

  /** Labels found on the schematic files, used only as extra net names. */
  public static Set<String> labels(Path directory) {
    Set<String> labels = new LinkedHashSet<>();
    if (directory == null || !Files.isDirectory(directory)) {
      return labels;
    }
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.kicad_sch")) {
      for (Path file : stream) {
        readSchematic(file, new LinkedHashMap<>(), labels);
      }
    } catch (IOException ignored) {
      return labels;
    }
    return labels;
  }

  private static void readSchematic(
      Path file, Map<String, SchematicPart> schematic, Set<String> labels) throws IOException {
    String text = withoutLibrarySymbols(Files.readString(file, StandardCharsets.UTF_8));
    collect(HIER, text, labels);
    collect(GLOBAL, text, labels);
    collect(LOCAL, text, labels);
    collect(SHEET_PIN, text, labels);
    String sheetFile = file.getFileName().toString();
    Matcher references = REFERENCE.matcher(text);
    while (references.find()) {
      String reference = references.group(1);
      if (!isPlacedReference(reference)) {
        continue;
      }
      schematic.putIfAbsent(reference, new SchematicPart(reference, "", sheetFile));
    }
    Matcher sheetFiles = SHEET_FILE.matcher(text);
    Matcher sheetNames = SHEET_NAME.matcher(text);
    Matcher uuids = UUID.matcher(text);
    List<String> files = all(sheetFiles);
    List<String> names = all(sheetNames);
    List<String> ids = all(uuids);
    int count = Math.min(files.size(), names.size());
    for (int i = 0; i < count; i++) {
      Path child = file.getParent().resolve(files.get(i));
      if (!Files.isRegularFile(child)) {
        continue;
      }
      String childText = withoutLibrarySymbols(Files.readString(child, StandardCharsets.UTF_8));
      Matcher childRefs = REFERENCE.matcher(childText);
      String instance = i < ids.size() ? ids.get(i) : names.get(i);
      while (childRefs.find()) {
        String reference = childRefs.group(1);
        if (!isPlacedReference(reference)) {
          continue;
        }
        schematic.put(
            reference, new SchematicPart(reference, names.get(i), files.get(i), instance));
      }
    }
  }

  /** Drops the lib_symbols block, whose Reference properties are only prefixes such as "C". */
  private static String withoutLibrarySymbols(String text) {
    int start = text.indexOf("(lib_symbols");
    if (start < 0) {
      return text;
    }
    int depth = 0;
    boolean quoted = false;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        if (c == '\\') {
          i++;
        } else if (c == '"') {
          quoted = false;
        }
      } else if (c == '"') {
        quoted = true;
      } else if (c == '(') {
        depth++;
      } else if (c == ')' && --depth == 0) {
        return text.substring(0, start) + text.substring(i + 1);
      }
    }
    return text;
  }

  private static void collect(Pattern pattern, String text, Set<String> labels) {
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      labels.add(matcher.group(1));
    }
  }

  private static List<String> all(Matcher matcher) {
    List<String> values = new ArrayList<>();
    while (matcher.find()) {
      values.add(matcher.group(1));
    }
    return values;
  }

  private static boolean isPlacedReference(String reference) {
    if (reference == null || reference.isBlank()) {
      return false;
    }
    char first = reference.charAt(0);
    return Character.isLetter(first) && !reference.startsWith("#");
  }

  private static String normalize(String name) {
    String value = name.strip();
    if (value.startsWith("/")) {
      value = value.substring(1);
    }
    if (value.endsWith("/")) {
      value = value.substring(0, value.length() - 1);
    }
    return value;
  }

  private static final class SchematicPart {
    final String reference;
    final String sheetName;
    final String sheetFile;
    final String instance;

    SchematicPart(String reference, String sheetName, String sheetFile) {
      this(reference, sheetName, sheetFile, sheetFile);
    }

    SchematicPart(String reference, String sheetName, String sheetFile, String instance) {
      this.reference = reference;
      this.sheetName = sheetName;
      this.sheetFile = sheetFile;
      this.instance = instance;
    }
  }
}
