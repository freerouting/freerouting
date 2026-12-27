package app.freerouting.logger;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.debug.DebugControl;
import app.freerouting.geometry.planar.Point;
import java.text.DecimalFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/// <summary> Provides logging functionality. </summary>
/**
 * Provides centralized logging functionality for the application. Wraps Log4j2 and maintains an
 * internal list of log entries for UI display.
 */
@SuppressWarnings("AbbreviationAsWordInName")
public final class FRLogger {

  private static final String LOGGER_NAME = "app.freerouting.Freerouting";
  public static final DecimalFormat defaultFloatFormat =
      new DecimalFormat("0.00", new java.text.DecimalFormatSymbols(java.util.Locale.US));
  public static final DecimalFormat defaultSignedFloatFormat =
      new DecimalFormat("+0.00;-0.00", new java.text.DecimalFormatSymbols(java.util.Locale.US));
  private static final HashMap<Integer, Instant> perfData = new HashMap<>();
  private static final LogEntries logEntries = new LogEntries();
  private static final CopyOnWriteArrayList<TraceEventListener> traceEventListeners =
      new CopyOnWriteArrayList<>();

  /** The number of distinct warnings whose repetitions are counted, to bound the memory. */
  private static final int COUNTED_WARNINGS = 1000;

  private static final ConcurrentHashMap<String, Long> warningCounts = new ConcurrentHashMap<>();
  public static boolean granularTraceEnabled;
  private static Logger logger;
  private static boolean enabled = true;

  private FRLogger() {}

  /**
   * Enables or disables logging globally.
   *
   * @param value true to enable logging, false to disable.
   */
  public static void setEnabled(boolean value) {
    enabled = value;
  }

  /**
   * Formats a duration in seconds into a human-readable string (hours, minutes, seconds).
   *
   * @param totalSeconds The total duration in seconds.
   * @return A formatted string representing the duration.
   */
  public static String formatDuration(double totalSeconds) {
    double seconds = totalSeconds;
    double minutes = seconds / 60.0;
    double hours = minutes / 60.0;

    hours = Math.floor(hours);
    minutes = Math.floor(minutes % 60.0);
    seconds = seconds % 60.0;

    String hoursText = hours > 0 ? (int) hours + (hours == 1 ? " hour " : " hours ") : "";

    String minutesText =
        minutes > 0 ? (int) minutes + (minutes == 1 ? " minute " : " minutes ") : "";

    return hoursText + minutesText + defaultFloatFormat.format(seconds) + " seconds";
  }

  /**
   * Formats a score with details about incomplete items and violations.
   *
   * @param score The routing score.
   * @param incomplete The number of unrouted items.
   * @param violations The number of design rule violations.
   * @return A formatted string representing the score and any issues.
   */
  public static String formatScore(float score, int incomplete, int violations) {
    StringBuilder sb = new StringBuilder(defaultFloatFormat.format(score));

    // Always include unrouted and violations for a consistent, parseable format
    sb.append(" (");
    sb.append(incomplete).append(" unrouted");
    sb.append(" and ");
    sb.append(violations).append(violations == 1 ? " violation" : " violations");
    sb.append(")");

    return sb.toString();
  }

  /**
   * Builds a structured key-value trace payload string.
   *
   * @param event the trace event name
   * @param phase optional routing phase
   * @param action optional action name
   * @param kvPairs optional additional key-value pairs
   * @return the formatted payload string
   */
  public static String buildTracePayload(
      String event, String phase, String action, String kvPairs) {
    StringBuilder sb = new StringBuilder();
    sb.append("event=").append(event);
    if (phase != null && !phase.isEmpty()) {
      sb.append(" phase=").append(phase);
    }
    if (action != null && !action.isEmpty()) {
      sb.append(" action=").append(action);
    }
    if (kvPairs != null && !kvPairs.isEmpty()) {
      sb.append(" ").append(kvPairs);
    }
    return sb.toString();
  }

  /**
   * Formats labels for one or more net numbers.
   *
   * @param board the board containing net definitions
   * @param netNumbers array of net numbers
   * @return a comma-separated net label string
   */
  public static String formatNetLabel(BasicBoard board, int[] netNumbers) {
    if (netNumbers == null || netNumbers.length == 0) {
      return "No net";
    }
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < netNumbers.length; i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append(formatNetLabel(board, netNumbers[i]));
    }
    return sb.toString();
  }

  /**
   * Formats a label for a single net number.
   *
   * @param board the board containing net definitions
   * @param netNumber the net number
   * @return the net label string
   */
  public static String formatNetLabel(BasicBoard board, int netNumber) {
    if (board == null || board.rules == null || board.rules.nets == null) {
      return "Net #" + netNumber + " (Unknown)";
    }
    if (netNumber <= board.rules.nets.maxNetNumber()) {
      return board.rules.nets.get(netNumber).toString();
    }
    return "Net #" + netNumber + " (Unknown)";
  }

  /**
   * Records the start time for a performance trace.
   *
   * @param perfId A unique identifier for the operation being traced (often the method name).
   */
  public static void traceEntry(String perfId) {
    if (!enabled) {
      return;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    perfData.put(perfId.hashCode(), Instant.now());
  }

  /**
   * Records the end of a performance trace and logs the duration.
   *
   * @param perfId A unique identifier for the operation being traced.
   * @return The duration of the operation in seconds.
   */
  public static double traceExit(String perfId) {
    if (!enabled) {
      return 0.0;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    return traceExit(perfId, null);
  }

  /**
   * Records the end of a performance trace with an optional result object and logs the duration.
   *
   * @param perfId A unique identifier for the operation being traced.
   * @param result An optional result object to include in the log message.
   * @return The duration of the operation in seconds.
   */
  public static double traceExit(String perfId, Object result) {
    if (!enabled) {
      return 0.0;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    long timeElapsed = 0;
    try {
      timeElapsed = Duration.between(perfData.get(perfId.hashCode()), Instant.now()).toMillis();
    } catch (Exception _) {
      // we can ignore this exception
    }

    perfData.remove(perfId.hashCode());
    if (timeElapsed < 0) {
      timeElapsed = 0;
    }

    String logMessage =
        "Method '"
            + perfId.replace("{}", result != null ? result.toString() : "(null)")
            + "' was performed in "
            + FRLogger.formatDuration(timeElapsed / 1000.0)
            + ".";

    FRLogger.trace(logMessage);

    return timeElapsed / 1000.0;
  }

  /**
   * Logs an INFO message.
   *
   * @param msg The message to log.
   * @param topic An optional topic UUID associated with the message.
   * @return The created LogEntry.
   */
  public static LogEntry info(String msg, UUID topic) {
    if (!enabled) {
      return null;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    logger.info(msg);

    return logEntries.add(LogEntryType.Info, msg, topic);
  }

  /**
   * Logs an INFO message without a topic.
   *
   * @param msg The message to log.
   * @return The created LogEntry.
   */
  public static LogEntry info(String msg) {
    return info(msg, null);
  }

  /**
   * Logs a WARNING message.
   *
   * @param msg The message to log.
   * @param topic An optional topic UUID associated with the message.
   * @return The created LogEntry.
   */
  public static LogEntry warn(String msg, UUID topic) {
    if (!enabled) {
      return null;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    var count = countWarning(msg);
    if (count >= 10) {
      if (!isPowerOfTen(count)) {
        return null;
      }
      msg += " (repeated " + count + " times)";
    }
    logger.warn(msg);

    return logEntries.add(LogEntryType.Warning, msg, topic);
  }

  /**
   * Logs a WARNING message without a topic.
   *
   * @param msg The message to log.
   * @return The created LogEntry.
   */
  public static LogEntry warn(String msg) {
    return warn(msg, null);
  }

  /**
   * Counts the occurrences of a warning. A warning repeated 10 times or more is logged only at
   * powers of ten, so that a warning raised in a loop cannot flood the log.
   */
  private static long countWarning(String msg) {
    if (msg == null
        || (warningCounts.size() >= COUNTED_WARNINGS && !warningCounts.containsKey(msg))) {
      return 1;
    }
    return warningCounts.merge(msg, 1L, Long::sum);
  }

  private static boolean isPowerOfTen(long n) {
    while (n % 10 == 0) {
      n /= 10;
    }
    return n == 1;
  }

  /**
   * Logs a DEBUG message.
   *
   * @param msg The message to log.
   * @param topic An optional topic UUID associated with the message.
   * @return The created LogEntry.
   */
  public static LogEntry debug(String msg, UUID topic) {
    if (!enabled) {
      return null;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    logger.debug(msg);

    return null;
  }

  /**
   * Logs a DEBUG message without a topic.
   *
   * @param msg The message to log.
   * @return The created LogEntry.
   */
  public static LogEntry debug(String msg) {
    return debug(msg, null);
  }

  /**
   * Logs an ERROR message with an exception.
   *
   * @param msg The message to log.
   * @param topic An optional topic UUID associated with the message.
   * @param exception The exception to log.
   * @return The created LogEntry.
   */
  public static LogEntry error(String msg, UUID topic, Throwable exception) {
    if (!enabled) {
      return null;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    if (exception == null) {
      logger.error(msg);
    } else {
      logger.error(msg, exception);
    }

    return logEntries.add(LogEntryType.Error, msg, topic, exception);
  }

  /**
   * Logs an ERROR message with an exception, but without a topic.
   *
   * @param msg The message to log.
   * @param exception The exception to log.
   * @return The created LogEntry.
   */
  public static LogEntry error(String msg, Throwable exception) {
    return error(msg, null, exception);
  }

  /**
   * Checks if TRACE level logging is enabled.
   *
   * @return true if TRACE logging is enabled, false otherwise.
   */
  public static boolean isTraceEnabled() {
    if (!enabled) {
      return false;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }
    return logger.isTraceEnabled();
  }

  /**
   * Returns true when a granular {@code trace(method, operation, message, impactedItems)} call has
   * an effect: granular TRACE output, or a debug session that may pause on it. Hot call sites check
   * it first, so that they do not build a message nobody reads.
   */
  public static boolean isGranularTraceActive() {
    return (enabled && granularTraceEnabled && isTraceEnabled())
        || DebugControl.getInstance().isActive();
  }

  /**
   * Logs a TRACE message.
   *
   * @param msg The message to log.
   * @return The created LogEntry.
   */
  public static LogEntry trace(String msg) {
    if (!enabled) {
      return null;
    }
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    logger.trace(msg);

    return null;
  }

  /**
   * Logs a granular TRACE message without impacted points and triggers a debug check.
   *
   * @param method the method name where the log originates
   * @param operation the operation type
   * @param message the log message details
   * @param impactedItems description of impacted items for debug filtering
   * @return true if the trace event was interesting to debug control
   */
  public static boolean trace(
      String method, String operation, String message, String impactedItems) {
    return trace(method, operation, message, impactedItems, null);
  }

  /**
   * Logs a granular TRACE message and triggers a debug check.
   *
   * @param method The method name where the log originates (e.g. "FoundConnectionInserter").
   * @param operation The operation type (e.g. "insertion", "removal").
   * @param message The details of the log message.
   * @param impactedItems A string describing the impacted items, separated by comma (e.g. "Net
   *     #1,Trace #123"). This string is used by DebugControl to filter execution.
   * @param impactedPoints List of points that the operation focused on
   */
  public static boolean trace(
      String method,
      String operation,
      String message,
      String impactedItems,
      Point[] impactedPoints) {
    if (enabled) {
      if (logger == null) {
        logger = LogManager.getLogger(LOGGER_NAME);
      }

      if (granularTraceEnabled
          && (impactedItems.isEmpty() || DebugControl.getInstance().isInterested(impactedItems))) {
        String formattedMessage =
            "[%s] [%s] %s: %s".formatted(method, operation, message, impactedItems);
        logger.trace(formattedMessage);
      }
    }

    boolean wasInterestingTraceEvent = DebugControl.getInstance().check(operation, impactedItems);
    if (wasInterestingTraceEvent) {
      publishTraceEvent(
          new TraceEvent(method, operation, message, impactedItems, impactedPoints, Instant.now()));
    }

    return wasInterestingTraceEvent;
  }

  /** Disables logging. */
  public static void disableLogging() {
    enabled = false;
  }

  /**
   * Gets the collection of log entries recorded by this logger.
   *
   * @return The LogEntries collection.
   */
  public static LogEntries getLogEntries() {
    return logEntries;
  }

  /**
   * Gets the underlying Log4j2 Logger instance.
   *
   * @return The Logger instance.
   */
  public static Logger getLogger() {
    if (logger == null) {
      logger = LogManager.getLogger(LOGGER_NAME);
    }

    return logger;
  }

  /** Adds a listener that will be notified of interesting trace events. */
  public static void addTraceEventListener(TraceEventListener listener) {
    traceEventListeners.add(listener);
  }

  /** Removes a listener from the list of trace event listeners. */
  public static void removeTraceEventListener(TraceEventListener listener) {
    traceEventListeners.remove(listener);
  }

  private static void publishTraceEvent(TraceEvent event) {
    for (TraceEventListener listener : traceEventListeners) {
      listener.onTraceEvent(event);
    }
  }
}
