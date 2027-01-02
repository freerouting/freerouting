package app.freerouting.io.kicad;

import app.freerouting.util.gson.GsonProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Schematic page of each footprint. The page instance is the KiCad {@code path}, not only the sheet
 * file name, because one file can be used twice. Parent and child pages stay distinct. The
 * footprint, value and pin data of each footprint are kept alongside.
 */
public final class KiCadFootprintPages {

  private static final Pattern FOOTPRINT = Pattern.compile("\\(footprint\\b");
  private static final Pattern REFERENCE =
      Pattern.compile("\\(property\\s+\"Reference\"\\s+\"([^\"]+)\"");
  private static final Pattern FP_TEXT_REFERENCE =
      Pattern.compile("\\(fp_text\\s+reference\\s+\"([^\"]+)\"");
  private static final Pattern PATH = Pattern.compile("\\(path\\s+\"([^\"]+)\"");
  private static final Pattern SHEET_NAME = Pattern.compile("\\(sheetname\\s+\"([^\"]*)\"");
  private static final Pattern SHEET_FILE = Pattern.compile("\\(sheetfile\\s+\"([^\"]*)\"");

  private static final String TEXT = "\"((?:[^\"\\\\]|\\\\.)*+)\"";
  private static final Pattern LIBRARY = Pattern.compile("^\\(footprint\\s+" + TEXT);
  private static final Pattern VALUE =
      Pattern.compile("\\((?:property\\s+\"Value\"|fp_text\\s+value)\\s+" + TEXT);
  private static final Pattern DESCRIPTION =
      Pattern.compile("\\(property\\s+\"Description\"\\s+" + TEXT);
  private static final Pattern PAD = Pattern.compile("\\(pad\\s+(?:\"([^\"]*)\"|([^\\s)]+))");
  private static final Pattern PIN_FUNCTION = Pattern.compile("\\(pinfunction\\s+" + TEXT);
  private static final Pattern PIN_TYPE = Pattern.compile("\\(pintype\\s+" + TEXT);

  /** Schematic data of one pad. {@code type} is a KiCad pin type such as {@code power_in}. */
  public record PinData(String function, String type) {
    /** Whether the schematic marks this pin as a power input or output. */
    public boolean power() {
      return type.startsWith("power_") && !type.contains("no_connect");
    }
  }

  /** What the board file says about one footprint. Missing text is empty. */
  public record Details(
      String footprint, String value, String description, Map<String, PinData> pins) {}

  /** Page of one footprint. {@code instance} is the path when present, otherwise the sheet name. */
  public record Page(String reference, String path, String sheetName, String sheetFile) {
    /** Stable identity of this page instance. The last path segment is the symbol, not the page. */
    public String instance() {
      String sheetPath = sheetInstancePath();
      if (!sheetPath.isBlank()) {
        return sheetPath;
      }
      if (sheetName != null && !sheetName.isBlank()) {
        return sheetName;
      }
      if (sheetFile != null && !sheetFile.isBlank()) {
        return sheetFile;
      }
      return "";
    }

    /** Parent instance path, or empty for a root page. */
    public String parentInstance() {
      String sheetPath = sheetInstancePath();
      if (sheetPath.isBlank()) {
        return "";
      }
      int slash = sheetPath.lastIndexOf('/');
      if (slash <= 0) {
        return "";
      }
      return sheetPath.substring(0, slash);
    }

    private String sheetInstancePath() {
      if (path == null || path.isBlank()) {
        return "";
      }
      String value = path.startsWith("/") ? path : "/" + path;
      int slash = value.lastIndexOf('/');
      if (slash <= 0) {
        return "/";
      }
      return value.substring(0, slash);
    }
  }

  private final Map<String, Page> pagesByReference;
  private final Map<String, Details> detailsByReference;

  private KiCadFootprintPages(
      Map<String, Page> pagesByReference, Map<String, Details> detailsByReference) {
    this.pagesByReference = Map.copyOf(pagesByReference);
    this.detailsByReference = Map.copyOf(detailsByReference);
  }

  /**
   * Keeps the pages of {@code live} and takes the footprint details from {@code file}, which also
   * knows pin types. Either may be {@code null}.
   */
  public static KiCadFootprintPages merge(KiCadFootprintPages live, KiCadFootprintPages file) {
    if (live == null) {
      return file;
    }
    if (file == null) {
      return live;
    }
    return new KiCadFootprintPages(live.pagesByReference, file.detailsByReference);
  }

  /** Returns the details of {@code reference}, or {@code null} when unknown. */
  public Details details(String reference) {
    return reference == null ? null : detailsByReference.get(reference);
  }

  private static Details detailsOf(String block) {
    Map<String, PinData> pins = new HashMap<>();
    Matcher pads = PAD.matcher(block);
    while (pads.find()) {
      int end = matchingEnd(block, pads.start());
      if (end < 0) {
        break;
      }
      String pad = block.substring(pads.start(), end);
      String type = text(PIN_TYPE, pad);
      String function = text(PIN_FUNCTION, pad);
      String number = pads.group(1) != null ? pads.group(1) : pads.group(2);
      if (!type.isEmpty() || !function.isEmpty()) {
        pins.putIfAbsent(number, new PinData(function, type));
      }
      pads.region(end, block.length());
    }
    return new Details(
        text(LIBRARY, block), text(VALUE, block), text(DESCRIPTION, block), Map.copyOf(pins));
  }

  private static String text(Pattern pattern, String block) {
    String value = first(pattern, block);
    return value == null ? "" : value;
  }

  /** Reads footprint pages from a board file. */
  public static KiCadFootprintPages read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8));
  }

  /** Parses footprint pages from board text. */
  public static KiCadFootprintPages parse(String text) {
    Map<String, Page> pages = new LinkedHashMap<>();
    Map<String, Details> details = new HashMap<>();
    if (text == null || text.isBlank()) {
      return new KiCadFootprintPages(pages, details);
    }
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
        starts.region(end, text.length());
        continue;
      }
      pages.put(
          reference,
          new Page(
              reference, first(PATH, block), first(SHEET_NAME, block), first(SHEET_FILE, block)));
      details.put(reference, detailsOf(block));
      starts.region(end, text.length());
    }
    return new KiCadFootprintPages(pages, details);
  }

  /**
   * Reads pages from KiCad JSON sent by the live plugin. Returns {@code null} when no component
   * reports a page field.
   */
  public static KiCadFootprintPages fromJson(byte[] json) {
    if (json == null || json.length == 0) {
      return null;
    }
    return fromJson(new String(json, StandardCharsets.UTF_8));
  }

  /** Same as {@link #fromJson(byte[])} for a JSON string. */
  public static KiCadFootprintPages fromJson(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    KiCadBoardJson board = GsonProvider.GSON.fromJson(json, KiCadBoardJson.class);
    if (board == null || board.components == null || board.components.isEmpty()) {
      return null;
    }
    Map<String, Page> pages = new LinkedHashMap<>();
    Map<String, Details> details = new HashMap<>();
    boolean any = false;
    for (KiCadBoardJson.ComponentJson component : board.components) {
      if (component == null || component.reference == null) {
        continue;
      }
      if (notBlank(component.path)
          || notBlank(component.sheetName)
          || notBlank(component.sheetFile)) {
        any = true;
      }
      pages.put(
          component.reference,
          new Page(component.reference, component.path, component.sheetName, component.sheetFile));
      details.put(
          component.reference,
          new Details(
              component.footprint == null ? "" : component.footprint,
              component.value == null ? "" : component.value,
              "",
              Map.of()));
    }
    return any ? new KiCadFootprintPages(pages, details) : null;
  }

  /** Returns the page of {@code reference}, or {@code null} when it was not in the file. */
  public Page page(String reference) {
    return pagesByReference.get(reference);
  }

  /** Every page, in board order. */
  public List<Page> pages() {
    return new ArrayList<>(pagesByReference.values());
  }

  /** Distinct page instances, in first-seen order. */
  public List<String> instances() {
    List<String> result = new ArrayList<>();
    for (Page page : pagesByReference.values()) {
      String instance = page.instance();
      if (!instance.isBlank() && !result.contains(instance)) {
        result.add(instance);
      }
    }
    return result;
  }

  private static String referenceOf(String block) {
    Matcher property = REFERENCE.matcher(block);
    if (property.find()) {
      return property.group(1);
    }
    Matcher text = FP_TEXT_REFERENCE.matcher(block);
    return text.find() ? text.group(1) : null;
  }

  private static String first(Pattern pattern, String block) {
    Matcher matcher = pattern.matcher(block);
    return matcher.find() ? matcher.group(1) : null;
  }

  private static boolean notBlank(String value) {
    return value != null && !value.isBlank();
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
