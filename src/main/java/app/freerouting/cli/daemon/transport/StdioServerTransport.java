package app.freerouting.cli.daemon.transport;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Cross-platform single-session {@link IpcServerTransport} backed by {@code stdin}/{@code stdout}.
 */
public final class StdioServerTransport implements IpcServerTransport {

  private final InputStream in;
  private final PrintStream out;
  private final AtomicBoolean accepted = new AtomicBoolean(false);
  private final AtomicBoolean closed = new AtomicBoolean(false);

  /** Creates a {@code stdio} transport over the given input and output streams. */
  public StdioServerTransport(InputStream in, PrintStream out) {
    this.in =
        in instanceof BufferedInputStream
            ? in
            : new BufferedInputStream(Objects.requireNonNull(in));
    this.out = Objects.requireNonNull(out);
  }

  @Override
  public String transportName() {
    return "stdio";
  }

  @Override
  public IpcChannel acceptNext() {
    if (closed.get() || !accepted.compareAndSet(false, true)) {
      return null;
    }
    return new StdioChannel(in, out);
  }

  @Override
  public void close() {
    closed.set(true);
  }

  private static final class StdioChannel implements IpcChannel {
    private final InputStream in;
    private final PrintStream out;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicBoolean channelClosed = new AtomicBoolean(false);

    private StdioChannel(InputStream in, PrintStream out) {
      this.in = in;
      this.out = out;
    }

    @Override
    public String readLine(int maxBytes) throws IOException {
      if (channelClosed.get()) {
        return null;
      }
      return Utf8LineReader.readLine(in, maxBytes);
    }

    @Override
    public void writeLine(String jsonLine) throws IOException {
      if (channelClosed.get()) {
        throw new IOException("Stdio channel is closed");
      }
      byte[] bytes = (jsonLine + "\n").getBytes(StandardCharsets.UTF_8);
      writeLock.lock();
      try {
        if (channelClosed.get()) {
          throw new IOException("Stdio channel is closed");
        }
        out.write(bytes);
        out.flush();
      } finally {
        writeLock.unlock();
      }
    }

    @Override
    public void close() {
      channelClosed.set(true);
    }
  }
}
