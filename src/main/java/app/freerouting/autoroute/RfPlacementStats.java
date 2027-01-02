package app.freerouting.autoroute;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Counts what iterative layout placement tried and kept. */
public final class RfPlacementStats {

  public static final String MOVES = "Moves and swaps";
  public static final String TURNS = "90-degree turns";
  public static final String GROUPS = "Group and page moves";
  public static final String LAYOUT_NET = "Suggestions from v22_layout";
  public static final String GRAPH_NET = "Suggestions from v26_2/B";
  public static final String RF_NET = "RF chains scored by v23_measured";

  /** Counts of one kind of change. */
  public static final class Row {
    public long tried;
    public long accepted;
    public long kept;
  }

  /** One point of the score curve. Lower scores are better. */
  public record Point(int round, long step, double score, String phase) {}

  public final Map<String, Row> rows = new LinkedHashMap<>();
  public final List<Point> curve = new ArrayList<>();
  public final Map<String, Long> networkCalls = new LinkedHashMap<>();
  public double firstScore;
  public double finalScore;
  public long steps;
  public int routingRounds;
  public int missing = -1;
  public int outsideRange;
  public int unroutedChains;
  public boolean stopped;

  RfPlacementStats() {
    for (String name : List.of(MOVES, TURNS, GROUPS, LAYOUT_NET, GRAPH_NET, RF_NET)) {
      rows.put(name, new Row());
    }
  }

  /** Counts of one kind of change. */
  public Row row(String name) {
    return rows.get(name);
  }

  void called(String name) {
    networkCalls.merge(name, 1L, Long::sum);
  }

  /** Changes tried after the first layout. */
  public long triedChanges() {
    return row(MOVES).tried + row(TURNS).tried + row(GROUPS).tried;
  }

  String networks() {
    List<String> used = new ArrayList<>();
    add(used, "v22_layout", LAYOUT_NET);
    add(used, "v26_2/B", GRAPH_NET);
    add(used, "v23_measured", RF_NET);
    return used.isEmpty() ? "none" : String.join(", ", used);
  }

  private void add(List<String> used, String label, String name) {
    if (networkCalls.containsKey(name)) {
      Row row = row(name);
      used.add(label + " " + row.accepted + "/" + row.tried + " accepted");
    }
  }

  List<String> table() {
    List<String> lines = new ArrayList<>();
    lines.add("Placement table | Change | Tried | Accepted | In the final layout");
    for (Map.Entry<String, Row> entry : rows.entrySet()) {
      Row row = entry.getValue();
      lines.add(
          String.format(
              Locale.ROOT,
              "Placement table | %s | %d | %d | %d",
              entry.getKey(),
              row.tried,
              row.accepted,
              row.kept));
    }
    return lines;
  }
}
