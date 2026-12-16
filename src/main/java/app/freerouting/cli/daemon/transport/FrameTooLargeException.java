package app.freerouting.cli.daemon.transport;

import java.io.IOException;

/** Thrown when an incoming NDJSON frame exceeds the configured maximum byte limit. */
public final class FrameTooLargeException extends IOException {

  private final int maxBytes;

  /** Creates a new exception with the configured frame limit. */
  public FrameTooLargeException(int maxBytes) {
    super("Incoming IPC frame exceeded maximum allowed size of " + maxBytes + " bytes");
    this.maxBytes = maxBytes;
  }

  /** Returns the configured maximum frame size in bytes. */
  public int maxBytes() {
    return maxBytes;
  }
}
