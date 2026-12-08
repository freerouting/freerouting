package app.freerouting.cli.daemon;

import app.freerouting.startup.LoggingBootstrap;
import java.io.InputStream;
import java.io.PrintStream;

/**
 * Early bootstrap helper that captures raw {@code stdin}/{@code stdout} and redirects {@code
 * System.out} to {@code System.err} before logging initialization when {@code --cli.daemon=stdio}
 * is requested.
 */
public final class DaemonCliBootstrap {

  /** Captured raw stdio streams for protocol communication. */
  public record CapturedStdio(InputStream in, PrintStream out, boolean stdioDaemonRequested) {}

  private DaemonCliBootstrap() {}

  /**
   * Checks startup arguments/environment for {@code stdio} daemon mode and, if active, captures raw
   * {@code System.in}/{@code System.out} and redirects {@code System.out} to {@code System.err}.
   */
  public static CapturedStdio captureIfStdioDaemon(String[] args) {
    InputStream rawIn = System.in;
    PrintStream rawOut = System.out;
    boolean stdioRequested = LoggingBootstrap.isStdioDaemonRequested(args);
    if (stdioRequested) {
      System.setOut(System.err);
    }
    return new CapturedStdio(rawIn, rawOut, stdioRequested);
  }
}
