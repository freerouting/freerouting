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

  /**
   * Signals the transport to unblock {@link #acceptNext()} and active I/O without releasing shared
   * native resources until {@link #close()} is called by the owning loop.
   */
  default void requestShutdown() {}

  @Override
  void close() throws IOException;
}
