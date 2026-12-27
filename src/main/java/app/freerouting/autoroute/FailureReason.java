package app.freerouting.autoroute;

import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;

/**
 * Captures the transient reason why MazeSearchEngine failed to find a route. This is attached to
 * {@link AutorouteAttemptResult} when a connection attempt ends in {@link
 * AutorouteAttemptState#FAILED} so that the final {@link AutorouteUnroutedReport} can show per-net,
 * deduplicated failure diagnostics instead of a generic "no connection found".
 *
 * <p>This record is immutable and short-lived: it is allocated only at give-up time (not per
 * expansion step) so it does not add GC pressure inside the maze search tight loop.
 */
public record FailureReason(FailureType type, String description, FailureContext context)
    implements Serializable {
  /**
   * Explicit {@code serialVersionUID = 0L} preserves binary compatibility with previously
   * serialized 2-component {@code FailureReason} records in {@code .frb} files: Java record
   * deserialization supplies {@code null} for the added {@code context} component, which the
   * compact constructor normalizes to {@link FailureContext#EMPTY}.
   */
  private static final long serialVersionUID = 0L;

  /**
   * Validates that {@code type} is non-null, normalizes null descriptions to empty string, and
   * normalizes null context to {@link FailureContext#EMPTY}.
   */
  public FailureReason {
    Objects.requireNonNull(type, "type must not be null");
    description = (description != null) ? description : "";
    context = (context != null) ? context : FailureContext.EMPTY;
  }

  /** Backward-compatible 2-argument constructor with an empty {@link FailureContext}. */
  public FailureReason(FailureType type, String description) {
    this(type, description, FailureContext.EMPTY);
  }

  /**
   * Optional, immutable structured diagnostic parameters populated only at give-up time so callers
   * (GUI, API, tests) can inspect machine-readable context without parsing English prose.
   *
   * @param netNumber Net number being routed when the failure occurred (nullable)
   * @param layerIndex Relevant board layer index, e.g., an inactive destination layer (nullable)
   * @param attemptedVias Number of via expansion attempts made before giving up (nullable)
   * @param rejectedStartDoors Number of start-pin escape doors rejected for width/clearance
   *     (nullable)
   * @param blockedObstacles Number of obstacle rooms that blocked expansion (nullable)
   */
  public record FailureContext(
      Integer netNumber,
      Integer layerIndex,
      Integer attemptedVias,
      Integer rejectedStartDoors,
      Integer blockedObstacles)
      implements Serializable {

    /** Shared empty context instance when no structured parameters are populated. */
    public static final FailureContext EMPTY = new FailureContext(null, null, null, null, null);

    /** Returns true if all structured context fields are null. */
    public boolean isEmpty() {
      return netNumber == null
          && layerIndex == null
          && attemptedVias == null
          && rejectedStartDoors == null
          && blockedObstacles == null;
    }
  }

  /**
   * High-level actionability category for a {@link FailureType}. Enables callers (routing loops,
   * GUI, REST API, and MCP clients) to group and react to failures without switching over every
   * fine-grained {@link FailureType} constant.
   */
  public enum FailureCategory {
    /** Board geometry or net setup prevents any DRC-legal route without editing the design. */
    DESIGN,

    /** Design rules (layer restrictions, trace width, clearance) conflict with physical pins. */
    RULES,

    /**
     * Routing congestion, clearance walls, via crowding, or rip-up restrictions blocked routing.
     */
    CONGESTION,

    /** Routing was stopped externally (timeout, thread stop request, or user cancellation). */
    INTERRUPTED,

    /** Internal engine initialization, backtracking/insertion failure, or unexpected exception. */
    INTERNAL
  }

  /**
   * The fine-grained reason why a routing attempt failed. Future contributors can add new constants
   * here without changing the plumbing that threads {@link FailureReason} up to the unrouted
   * report.
   */
  public enum FailureType {
    /**
     * The expansion list was exhausted and no DRC-legal path to the destination exists. This is the
     * most common cause: clearance walls, missing via paths, or fully blocked routing layers.
     */
    CLEARANCE_WALKED_EXHAUSTED(FailureCategory.CONGESTION, true, false),

    /**
     * The search stopped while the expansion was still in progress: its step or time limit was
     * reached, or the routing thread requested a stop (user cancel or global timeout).
     */
    TIME_LIMIT_EXCEEDED(FailureCategory.INTERRUPTED, false, false),

    /**
     * {@link MazeSearchEngine#getInstance} could not create the search engine (e.g. because the
     * start/destination sets had no valid tree shapes, or an exception was thrown during init).
     */
    INITIALIZATION_FAILED(FailureCategory.INTERNAL, false, false),

    /**
     * Destination items were supplied but none of them had a usable tree shape on an active layer,
     * so the maze had nothing to aim at.
     */
    NO_VALID_DESTINATION_ITEMS(FailureCategory.DESIGN, false, true),

    /**
     * The maze search could not take even a first step: the start items produced no accessible
     * expansion doors, i.e. the start pin or pad is fully encapsulated by keepouts, adjacent pads,
     * or traces, and no escape route into free space exists.
     */
    START_PIN_ESCAPE_FAILED(FailureCategory.CONGESTION, true, false),

    /**
     * Via placement was attempted during the search, but every candidate via location failed the
     * DRC or via-mask checks, so not a single via expansion element was ever accepted.
     */
    VIA_PLACEMENT_BLOCKED(FailureCategory.CONGESTION, true, false),

    /**
     * The router hit its maximum allowed rip-up/shove retry depth. It did not run out of wall-clock
     * time, but it detected a cyclic conflict where traces were endlessly shoving each other back
     * and forth.
     */
    MAX_RIPUP_DEPTH_REACHED(FailureCategory.CONGESTION, true, false),

    /**
     * The net's routing layer restrictions conflict with the physical board. For example, the net
     * class forces routing on the "Top" layer, but the destination is a surface-mount pad on the
     * "Bottom" layer with no via allowed.
     */
    LAYER_RESTRICTION_CONFLICT(FailureCategory.RULES, false, true),

    /**
     * The maze search found a connection, but it could not be backtracked into concrete board items
     * and inserted (internal locator or inserter failure).
     */
    CONNECTION_INSERTION_FAILED(FailureCategory.INTERNAL, false, false),

    /**
     * The connection was inserted, but strict DRC enforcement found clearance violations among the
     * newly inserted items, so the whole connection was ripped and the attempt counts as failed.
     */
    STRICT_DRC_REJECTED(FailureCategory.CONGESTION, true, false),

    /**
     * An unexpected exception aborted the routing attempt before a normal give-up condition was
     * reached. The exception itself is logged with an error-level stack trace.
     */
    UNEXPECTED_EXCEPTION(FailureCategory.INTERNAL, false, false),

    /**
     * Start-pin expansion doors were found, but all of them were rejected because the configured
     * trace width plus clearance is too wide to fit the start pad or escape corridor.
     */
    TRACE_WIDTH_TOO_WIDE(FailureCategory.RULES, false, true),

    /**
     * The maze search was blocked by existing traces or vias while rip-up was disabled for this
     * routing pass.
     */
    RIPUP_DISALLOWED(FailureCategory.CONGESTION, true, false),

    /**
     * The maze search was blocked by unrippable or protected obstacles (such as fixed items,
     * keepouts, or nets protected by rip-up memory / routed-first rules) and no alternative path
     * was found.
     */
    RIPUP_BLOCKED(FailureCategory.CONGESTION, true, false),

    /**
     * The connection is blocked by the board design itself (for example, a pin overlapping foreign
     * copper or a rule-blocked pad), so no DRC-legal route can exist without modifying the design.
     */
    DESIGN_BLOCKED(FailureCategory.DESIGN, false, true);

    private final FailureCategory category;
    private final boolean retryableWithRipup;
    private final boolean permanentBoardOrRuleBlocker;

    FailureType(
        FailureCategory category, boolean retryableWithRipup, boolean permanentBoardOrRuleBlocker) {
      this.category = category;
      this.retryableWithRipup = retryableWithRipup;
      this.permanentBoardOrRuleBlocker = permanentBoardOrRuleBlocker;
    }

    /** Returns the coarse actionability category for this failure type. */
    public FailureCategory category() {
      return this.category;
    }

    /**
     * Returns true if retrying in a subsequent pass with rip-up enabled or different routing order
     * may resolve this failure.
     */
    public boolean isRetryableWithRipup() {
      return this.retryableWithRipup;
    }

    /**
     * Returns true if this failure indicates a board geometry or design-rule blocker that cannot be
     * resolved by routing retries alone without changing the board or rules.
     */
    public boolean isPermanentBoardOrRuleBlocker() {
      return this.permanentBoardOrRuleBlocker;
    }

    /** Returns the i18n resource bundle key for this failure type's localized display name. */
    public String messageKey() {
      return "failure_type_" + this.name().toLowerCase(Locale.ROOT);
    }

    /** Returns the i18n resource bundle key for this failure type's localized user guidance. */
    public String guidanceKey() {
      return "failure_guidance_" + this.name().toLowerCase(Locale.ROOT);
    }
  }
}
