package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;

/** How much work iterative layout placement does. Each level has a fixed number of steps. */
public enum PlacementEffort {
  @SerializedName(
      value = "Fast",
      alternate = {"fast", "FAST"})
  FAST("Fast", 2_000, 400_000, 1, 0),
  @SerializedName(
      value = "Normal",
      alternate = {"normal", "NORMAL"})
  NORMAL("Normal", 20_000, 4_000_000, 3, 0),
  @SerializedName(
      value = "Thorough",
      alternate = {"thorough", "THOROUGH"})
  THOROUGH("Thorough", 50_000, 10_000_000, 4, 4);

  private final String label;
  private final int stepsPerPart;
  private final int maxSteps;
  private final int starts;
  private final int routingRounds;

  PlacementEffort(String label, int stepsPerPart, int maxSteps, int starts, int routingRounds) {
    this.label = label;
    this.stepsPerPart = stepsPerPart;
    this.maxSteps = maxSteps;
    this.starts = starts;
    this.routingRounds = routingRounds;
  }

  /** Number of trial changes for a board with the given number of movable parts. */
  public int steps(int parts) {
    return (int) Math.min(maxSteps, (long) stepsPerPart * parts);
  }

  /** Number of rule-based starting layouts. */
  public int starts() {
    return starts;
  }

  /** Largest number of rounds that learn from a short routing pass. */
  public int routingRounds() {
    return routingRounds;
  }

  @Override
  public String toString() {
    return label;
  }
}
