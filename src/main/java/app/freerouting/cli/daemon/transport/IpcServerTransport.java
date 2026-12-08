package app.freerouting.cli.daemon.transport;

import java.io.IOException;

/** Server transport that accepts sequential {@link IpcChannel} client connections. */
public interface IpcServerTransport extends AutoCloseable {

  /** Returns the short transport identifier reported in the {@code ready} handshake. */
  String transportName();

  /**
   * Blocks until the next client connects, or returns {@code null} when no more clients will be
   * accepted (e.g. EOF in {@code stdio} mode or transport closed).
   *
   * @return connected client channel, or {@code null} to stop the accept loop
   * @throws IOException if accepting the connection fails unexpectedly
   */
  IpcChannel acceptNext() throws IOException;

  @Override
  void close() throws IOException;
}
