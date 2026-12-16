package app.freerouting.core.scoring;

import app.freerouting.autoroute.FailureReason;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;
import java.util.Objects;

/**
 * Wire-stable summary of the latest structured routing failure for a currently unrouted net.
 *
 * <p>Decouples external JSON/OpenAPI/MCP schemas from internal {@code app.freerouting.autoroute}
 * enum types while preserving failure type, actionability category, retryability, permanent-blocker
 * classification, and diagnostic description.
 */
@Schema(
    name = "UnroutedNetFailure",
    description = "Structured failure summary for a currently unrouted net")
public class UnroutedNetFailure implements Serializable {

  private static final long serialVersionUID = 1L;

  @SerializedName("net_name")
  @Schema(name = "net_name", description = "Name of the unrouted net")
  public String netName;

  @SerializedName("failure_type")
  @Schema(
      name = "failure_type",
      description =
          "Fine-grained failure type identifier (e.g. CLEARANCE_WALKED_EXHAUSTED,"
              + " LAYER_RESTRICTION_CONFLICT)")
  public String failureType;

  @SerializedName("category")
  @Schema(
      name = "category",
      description =
          "High-level actionability category (DESIGN, RULES, CONGESTION, INTERRUPTED, INTERNAL)")
  public String category;

  @SerializedName("retryable")
  @Schema(
      name = "retryable",
      description =
          "Whether retrying in a subsequent pass with rip-up enabled or a different routing order"
              + " may resolve this failure")
  public boolean retryable;

  @SerializedName("permanent_blocker")
  @Schema(
      name = "permanent_blocker",
      description =
          "Whether this failure indicates a permanent board geometry or design-rule blocker that"
              + " cannot be resolved by retries alone")
  public boolean permanentBlocker;

  @SerializedName("description")
  @Schema(
      name = "description",
      description = "Human-readable diagnostic description of the latest failure for this net")
  public String description;

  /** Creates an empty instance for Gson deserialization. */
  public UnroutedNetFailure() {}

  /** Creates a structured unrouted-net failure summary. */
  public UnroutedNetFailure(
      String netName,
      String failureType,
      String category,
      boolean retryable,
      boolean permanentBlocker,
      String description) {
    this.netName = netName;
    this.failureType = failureType;
    this.category = category;
    this.retryable = retryable;
    this.permanentBlocker = permanentBlocker;
    this.description = description;
  }

  /** Converts a core {@link FailureReason} for {@code netName} into a wire-stable summary. */
  public static UnroutedNetFailure fromFailureReason(String netName, FailureReason reason) {
    Objects.requireNonNull(netName, "netName must not be null");
    Objects.requireNonNull(reason, "reason must not be null");
    FailureReason.FailureType type = reason.type();
    return new UnroutedNetFailure(
        netName,
        type.name(),
        type.category().name(),
        type.isRetryableWithRipup(),
        type.isPermanentBoardOrRuleBlocker(),
        reason.description());
  }

  @Override
  public boolean equals(Object obj) {
    if (this == obj) {
      return true;
    }
    if (!(obj instanceof UnroutedNetFailure other)) {
      return false;
    }
    return retryable == other.retryable
        && permanentBlocker == other.permanentBlocker
        && Objects.equals(netName, other.netName)
        && Objects.equals(failureType, other.failureType)
        && Objects.equals(category, other.category)
        && Objects.equals(description, other.description);
  }

  @Override
  public int hashCode() {
    return Objects.hash(netName, failureType, category, retryable, permanentBlocker, description);
  }

  @Override
  public String toString() {
    return "UnroutedNetFailure{"
        + "netName='"
        + netName
        + '\''
        + ", failureType='"
        + failureType
        + '\''
        + ", category='"
        + category
        + '\''
        + ", retryable="
        + retryable
        + ", permanentBlocker="
        + permanentBlocker
        + ", description='"
        + description
        + '\''
        + '}';
  }
}
