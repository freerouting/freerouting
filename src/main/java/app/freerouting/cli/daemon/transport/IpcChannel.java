package app.freerouting.cli.daemon.transport;

import java.io.IOException;

/** Bidirectional line-framed UTF-8 IPC channel for a single daemon client connection. */
public interface IpcChannel extends AutoCloseable {

  /**
   * Reads the next UTF-8 line (without trailing CR/LF), or returns {@code null} on EOF / client
   * disconnect.
   *
   * @param maxBytes maximum allowed line length in bytes before throwing {@link
   *     FrameTooLargeException}
   * @return the decoded UTF-8 line, or {@code null} on clean EOF / disconnect
   * @throws FrameTooLargeException if the frame exceeds {@code maxBytes}
   * @throws IOException if an underlying transport read error occurs
   */
  String readLine(int maxBytes) throws IOException;

  /**
   * Thread-safely writes one single-line UTF-8 NDJSON frame followed by {@code \n} and flushes.
   *
   * @param jsonLine single-line JSON payload (must not contain embedded newlines)
   * @throws IOException if the write fails or the channel is closed
   */
  void writeLine(String jsonLine) throws IOException;

  @Override
  void close() throws IOException;
}
