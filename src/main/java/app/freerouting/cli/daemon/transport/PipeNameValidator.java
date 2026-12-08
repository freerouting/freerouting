package app.freerouting.cli.daemon.transport;

import java.util.regex.Pattern;

/** Validates and normalizes Windows Named Pipe names to prevent path traversal or injection. */
public final class PipeNameValidator {

  private static final String PIPE_PREFIX = "\\\\.\\pipe\\";
  private static final Pattern VALID_PIPE_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  private PipeNameValidator() {}

  /**
   * Validates {@code rawPipeName} (with or without an optional {@code \\.\pipe\} prefix) and
   * returns the full Windows Named Pipe path {@code \\.\pipe\<name>}.
   *
   * @throws IllegalArgumentException if the name is null, blank, contains path separators / {@code
   *     ..}, or violates {@code ^[A-Za-z0-9._-]{1,128}$}
   */
  public static String validateAndNormalize(String rawPipeName) {
    if (rawPipeName == null || rawPipeName.isBlank()) {
      throw new IllegalArgumentException("Pipe name must not be null or blank");
    }
    String trimmed = rawPipeName.trim();
    if (trimmed.regionMatches(true, 0, PIPE_PREFIX, 0, PIPE_PREFIX.length())) {
      trimmed = trimmed.substring(PIPE_PREFIX.length());
    }
    if (".".equals(trimmed) || "..".equals(trimmed) || trimmed.contains("..")) {
      throw new IllegalArgumentException("Invalid pipe name: '" + rawPipeName + "'");
    }
    if (!VALID_PIPE_NAME.matcher(trimmed).matches()) {
      throw new IllegalArgumentException(
          "Invalid pipe name '"
              + rawPipeName
              + "': must match ^[A-Za-z0-9._-]{1,128}$ (with optional \\\\.\\pipe\\ prefix)");
    }
    return PIPE_PREFIX + trimmed;
  }
}
