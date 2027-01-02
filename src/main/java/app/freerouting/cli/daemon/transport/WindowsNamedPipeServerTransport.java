package app.freerouting.cli.daemon.transport;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Windows Named Pipe {@link IpcServerTransport} using Win32 Overlapped I/O via Java 25 FFM.
 *
 * <p>Uses {@code FILE_FLAG_FIRST_PIPE_INSTANCE | FILE_FLAG_OVERLAPPED} and {@code
 * PIPE_REJECT_REMOTE_CLIENTS} so local CAD plugins get full-duplex bidirectional streaming without
 * external native libraries.
 */
public final class WindowsNamedPipeServerTransport implements IpcServerTransport {

  private static final int BUFFER_SIZE = 64 * 1024;

  private final String fullPipePath;
  private final long acceptTimeoutMs;
  private final Arena serverArena;
  private final MemorySegment pipeHandle;
  private final MemorySegment connectEvent;
  private final MemorySegment shutdownEvent;
  private final AtomicBoolean closed = new AtomicBoolean(false);
  private final ReentrantLock lifecycleLock = new ReentrantLock();
  private boolean resourcesClosed = false;

  /**
   * Creates and binds a Windows Named Pipe server at {@code \\.\pipe\<name>} with no idle accept
   * timeout.
   *
   * @param pipeName bare pipe name or full {@code \\.\pipe\<name>} path
   * @throws IOException if not running on Windows or if pipe creation fails
   */
  public WindowsNamedPipeServerTransport(String pipeName) throws IOException {
    this(pipeName, 0L);
  }

  /**
   * Creates and binds a Windows Named Pipe server at {@code \\.\pipe\<name>}.
   *
   * @param pipeName bare pipe name or full {@code \\.\pipe\<name>} path
   * @param acceptTimeoutMs optional timeout in milliseconds while waiting for a client connection
   *     ({@code <= 0} waits indefinitely)
   * @throws IOException if not running on Windows or if pipe creation fails
   */
  public WindowsNamedPipeServerTransport(String pipeName, long acceptTimeoutMs) throws IOException {
    if (!isWindows()) {
      throw new IOException(
          "Windows Named Pipes (--cli.daemon=pipe) are only supported on Windows. "
              + "Use --cli.daemon=stdio on this platform.");
    }
    this.fullPipePath = PipeNameValidator.validateAndNormalize(pipeName);
    this.acceptTimeoutMs = Math.max(0L, acceptTimeoutMs);
    this.serverArena = Arena.ofShared();

    boolean success = false;
    MemorySegment pipe = MemorySegment.NULL;
    MemorySegment connEv = MemorySegment.NULL;
    MemorySegment shutEv = MemorySegment.NULL;
    try {
      MemorySegment callState = serverArena.allocate(Win32NamedPipeBindings.CAPTURE_STATE_LAYOUT);
      MemorySegment widePath = Win32NamedPipeBindings.allocateWideString(serverArena, fullPipePath);

      int openMode =
          Win32NamedPipeBindings.PIPE_ACCESS_DUPLEX
              | Win32NamedPipeBindings.FILE_FLAG_OVERLAPPED
              | Win32NamedPipeBindings.FILE_FLAG_FIRST_PIPE_INSTANCE;
      int pipeMode =
          Win32NamedPipeBindings.PIPE_TYPE_BYTE
              | Win32NamedPipeBindings.PIPE_READMODE_BYTE
              | Win32NamedPipeBindings.PIPE_WAIT
              | Win32NamedPipeBindings.PIPE_REJECT_REMOTE_CLIENTS;

      pipe =
          Win32NamedPipeBindings.createNamedPipeW(
              callState, widePath, openMode, pipeMode, 1, BUFFER_SIZE, BUFFER_SIZE, 0);
      if (pipe.equals(Win32NamedPipeBindings.INVALID_HANDLE_VALUE)
          || pipe.equals(MemorySegment.NULL)) {
        int err = Win32NamedPipeBindings.lastError(callState);
        throw new IOException(
            "CreateNamedPipeW failed for '" + fullPipePath + "' (Win32 error " + err + ")");
      }

      connEv = Win32NamedPipeBindings.createManualResetEvent(callState);
      if (connEv.equals(MemorySegment.NULL)) {
        int err = Win32NamedPipeBindings.lastError(callState);
        throw new IOException("CreateEventW (connect) failed (Win32 error " + err + ")");
      }

      shutEv = Win32NamedPipeBindings.createManualResetEvent(callState);
      if (shutEv.equals(MemorySegment.NULL)) {
        int err = Win32NamedPipeBindings.lastError(callState);
        throw new IOException("CreateEventW (shutdown) failed (Win32 error " + err + ")");
      }

      this.pipeHandle = pipe;
      this.connectEvent = connEv;
      this.shutdownEvent = shutEv;
      success = true;
    } finally {
      if (!success) {
        closeIfValid(connEv);
        closeIfValid(shutEv);
        closeIfValid(pipe);
        serverArena.close();
      }
    }
  }

  /** Returns the normalized {@code \\.\pipe\<name>} path. */
  public String fullPipePath() {
    return fullPipePath;
  }

  @Override
  public String transportName() {
    return "pipe";
  }

  @Override
  public IpcChannel acceptNext() throws IOException {
    if (closed.get()) {
      return null;
    }

    try (Arena waitArena = Arena.ofConfined()) {
      MemorySegment callState = waitArena.allocate(Win32NamedPipeBindings.CAPTURE_STATE_LAYOUT);
      MemorySegment overlapped = waitArena.allocate(Win32NamedPipeBindings.OVERLAPPED_LAYOUT);
      Win32NamedPipeBindings.resetEvent(connectEvent);
      Win32NamedPipeBindings.initOverlapped(overlapped, connectEvent);

      int ok = Win32NamedPipeBindings.connectNamedPipe(callState, pipeHandle, overlapped);
      if (ok == 0) {
        int err = Win32NamedPipeBindings.lastError(callState);
        if (err == Win32NamedPipeBindings.ERROR_IO_PENDING) {
          MemorySegment handles = waitArena.allocate(ValueLayout.ADDRESS, 2);
          handles.setAtIndex(ValueLayout.ADDRESS, 0, connectEvent);
          handles.setAtIndex(ValueLayout.ADDRESS, 1, shutdownEvent);
          int waitTimeout =
              acceptTimeoutMs > 0L
                  ? (int) Math.min(acceptTimeoutMs, Integer.MAX_VALUE - 1)
                  : Win32NamedPipeBindings.INFINITE;
          int wait =
              Win32NamedPipeBindings.waitForMultipleObjects(callState, 2, handles, 0, waitTimeout);
          if (wait == Win32NamedPipeBindings.WAIT_TIMEOUT
              || wait == Win32NamedPipeBindings.WAIT_OBJECT_0 + 1
              || closed.get()) {
            Win32NamedPipeBindings.cancelIoEx(pipeHandle, overlapped);
            MemorySegment cancelTransferred = waitArena.allocate(ValueLayout.JAVA_INT);
            Win32NamedPipeBindings.getOverlappedResult(
                callState, pipeHandle, overlapped, cancelTransferred, 1);
            return null;
          }
          if (wait != Win32NamedPipeBindings.WAIT_OBJECT_0) {
            int waitErr = Win32NamedPipeBindings.lastError(callState);
            throw new IOException("WaitForMultipleObjects failed (Win32 error " + waitErr + ")");
          }
          MemorySegment transferred = waitArena.allocate(ValueLayout.JAVA_INT);
          int ovOk =
              Win32NamedPipeBindings.getOverlappedResult(
                  callState, pipeHandle, overlapped, transferred, 1);
          if (ovOk == 0) {
            int ovErr = Win32NamedPipeBindings.lastError(callState);
            if (ovErr == Win32NamedPipeBindings.ERROR_OPERATION_ABORTED || closed.get()) {
              return null;
            }
            throw new IOException(
                "ConnectNamedPipe GetOverlappedResult failed (Win32 error " + ovErr + ")");
          }
        } else if (err != Win32NamedPipeBindings.ERROR_PIPE_CONNECTED) {
          throw new IOException("ConnectNamedPipe failed (Win32 error " + err + ")");
        }
      }
    }

    if (closed.get()) {
      Win32NamedPipeBindings.disconnectNamedPipe(pipeHandle);
      return null;
    }

    return new NamedPipeChannel(pipeHandle, shutdownEvent);
  }

  @Override
  public void requestShutdown() {
    lifecycleLock.lock();
    try {
      if (!resourcesClosed && closed.compareAndSet(false, true)) {
        Win32NamedPipeBindings.setEvent(shutdownEvent);
      }
    } finally {
      lifecycleLock.unlock();
    }
  }

  @Override
  public void close() {
    lifecycleLock.lock();
    try {
      if (resourcesClosed) {
        return;
      }
      resourcesClosed = true;
      closed.set(true);
      Win32NamedPipeBindings.setEvent(shutdownEvent);
      Win32NamedPipeBindings.cancelIoEx(pipeHandle, MemorySegment.NULL);
      Win32NamedPipeBindings.disconnectNamedPipe(pipeHandle);
      closeIfValid(connectEvent);
      closeIfValid(shutdownEvent);
      closeIfValid(pipeHandle);
      serverArena.close();
    } finally {
      lifecycleLock.unlock();
    }
  }

  private static void closeIfValid(MemorySegment handle) {
    if (handle != null
        && !handle.equals(MemorySegment.NULL)
        && !handle.equals(Win32NamedPipeBindings.INVALID_HANDLE_VALUE)) {
      Win32NamedPipeBindings.closeHandle(handle);
    }
  }

  private static boolean isWindows() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
  }

  /** Full-duplex overlapped Win32 Named Pipe channel for one connected client. */
  private static final class NamedPipeChannel implements IpcChannel {
    private final MemorySegment pipeHandle;
    private final MemorySegment shutdownEvent;
    private final Arena channelArena = Arena.ofShared();
    private final MemorySegment readEvent;
    private final MemorySegment writeEvent;
    private final MemorySegment readBuffer;
    private final MemorySegment readOverlapped;
    private final MemorySegment readCallState;
    private final MemorySegment readBytesTransferred;
    private final MemorySegment readWaitHandles;
    private final MemorySegment writeOverlapped;
    private final MemorySegment writeBuffer;
    private final MemorySegment writeCallState;
    private final MemorySegment writeBytesTransferred;
    private final MemorySegment writeWaitHandles;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicBoolean channelClosed = new AtomicBoolean(false);
    private final InputStream pipeInputStream;

    private NamedPipeChannel(MemorySegment pipeHandle, MemorySegment shutdownEvent)
        throws IOException {
      this.pipeHandle = pipeHandle;
      this.shutdownEvent = shutdownEvent;
      this.readCallState = channelArena.allocate(Win32NamedPipeBindings.CAPTURE_STATE_LAYOUT);
      this.writeCallState = channelArena.allocate(Win32NamedPipeBindings.CAPTURE_STATE_LAYOUT);
      this.readEvent = Win32NamedPipeBindings.createManualResetEvent(readCallState);
      this.writeEvent = Win32NamedPipeBindings.createManualResetEvent(writeCallState);
      if (readEvent.equals(MemorySegment.NULL) || writeEvent.equals(MemorySegment.NULL)) {
        closeIfValid(readEvent);
        closeIfValid(writeEvent);
        channelArena.close();
        throw new IOException("Failed to create overlapped I/O events for NamedPipeChannel");
      }

      this.readBuffer = channelArena.allocate(BUFFER_SIZE);
      this.readOverlapped = channelArena.allocate(Win32NamedPipeBindings.OVERLAPPED_LAYOUT);
      this.readBytesTransferred = channelArena.allocate(ValueLayout.JAVA_INT);
      this.readWaitHandles = channelArena.allocate(ValueLayout.ADDRESS, 2);
      this.readWaitHandles.setAtIndex(ValueLayout.ADDRESS, 0, readEvent);
      this.readWaitHandles.setAtIndex(ValueLayout.ADDRESS, 1, shutdownEvent);

      this.writeOverlapped = channelArena.allocate(Win32NamedPipeBindings.OVERLAPPED_LAYOUT);
      this.writeBuffer = channelArena.allocate(BUFFER_SIZE);
      this.writeBytesTransferred = channelArena.allocate(ValueLayout.JAVA_INT);
      this.writeWaitHandles = channelArena.allocate(ValueLayout.ADDRESS, 2);
      this.writeWaitHandles.setAtIndex(ValueLayout.ADDRESS, 0, writeEvent);
      this.writeWaitHandles.setAtIndex(ValueLayout.ADDRESS, 1, shutdownEvent);

      this.pipeInputStream = new PipeInputStream();
    }

    @Override
    public String readLine(int maxBytes) throws IOException {
      if (channelClosed.get()) {
        return null;
      }
      return Utf8LineReader.readLine(pipeInputStream, maxBytes);
    }

    @Override
    public void writeLine(String jsonLine) throws IOException {
      if (channelClosed.get()) {
        throw new IOException("Named pipe channel is closed");
      }
      byte[] bytes = (jsonLine + "\n").getBytes(StandardCharsets.UTF_8);
      writeLock.lock();
      try {
        if (channelClosed.get()) {
          throw new IOException("Named pipe channel is closed");
        }
        int offset = 0;
        while (offset < bytes.length) {
          int chunk = Math.min(BUFFER_SIZE, bytes.length - offset);
          MemorySegment.copy(bytes, offset, writeBuffer, ValueLayout.JAVA_BYTE, 0, chunk);

          Win32NamedPipeBindings.resetEvent(writeEvent);
          Win32NamedPipeBindings.initOverlapped(writeOverlapped, writeEvent);
          writeBytesTransferred.set(ValueLayout.JAVA_INT, 0, 0);

          int ok =
              Win32NamedPipeBindings.writeFile(
                  writeCallState,
                  pipeHandle,
                  writeBuffer,
                  chunk,
                  writeBytesTransferred,
                  writeOverlapped);
          int written;
          if (ok != 0) {
            written = writeBytesTransferred.get(ValueLayout.JAVA_INT, 0);
          } else {
            int err = Win32NamedPipeBindings.lastError(writeCallState);
            if (err != Win32NamedPipeBindings.ERROR_IO_PENDING) {
              throw new IOException("WriteFile to named pipe failed (Win32 error " + err + ")");
            }
            int wait =
                Win32NamedPipeBindings.waitForMultipleObjects(
                    writeCallState, 2, writeWaitHandles, 0, Win32NamedPipeBindings.INFINITE);
            if (wait == Win32NamedPipeBindings.WAIT_OBJECT_0 + 1 || channelClosed.get()) {
              Win32NamedPipeBindings.cancelIoEx(pipeHandle, writeOverlapped);
              throw new IOException("Named pipe closed during write");
            }
            if (wait != Win32NamedPipeBindings.WAIT_OBJECT_0) {
              int waitErr = Win32NamedPipeBindings.lastError(writeCallState);
              throw new IOException("WriteFile wait failed (Win32 error " + waitErr + ")");
            }
            int ovOk =
                Win32NamedPipeBindings.getOverlappedResult(
                    writeCallState, pipeHandle, writeOverlapped, writeBytesTransferred, 1);
            if (ovOk == 0) {
              int ovErr = Win32NamedPipeBindings.lastError(writeCallState);
              throw new IOException(
                  "WriteFile GetOverlappedResult failed (Win32 error " + ovErr + ")");
            }
            written = writeBytesTransferred.get(ValueLayout.JAVA_INT, 0);
          }
          if (written <= 0) {
            throw new IOException("WriteFile wrote 0 bytes to named pipe");
          }
          offset += written;
        }
      } finally {
        writeLock.unlock();
      }
    }

    @Override
    public void close() {
      if (!channelClosed.compareAndSet(false, true)) {
        return;
      }
      Win32NamedPipeBindings.cancelIoEx(pipeHandle, readOverlapped);
      Win32NamedPipeBindings.flushFileBuffers(pipeHandle);
      Win32NamedPipeBindings.disconnectNamedPipe(pipeHandle);
      closeIfValid(readEvent);
      closeIfValid(writeEvent);
      channelArena.close();
    }

    private final class PipeInputStream extends InputStream {
      private final byte[] localBuf = new byte[BUFFER_SIZE];
      private int pos = 0;
      private int limit = 0;

      @Override
      public int read() throws IOException {
        if (pos >= limit) {
          int n = fillBuffer();
          if (n <= 0) {
            return -1;
          }
        }
        return localBuf[pos++] & 0xFF;
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
          return 0;
        }
        if (pos >= limit) {
          int n = fillBuffer();
          if (n <= 0) {
            return -1;
          }
        }
        int avail = Math.min(len, limit - pos);
        System.arraycopy(localBuf, pos, b, off, avail);
        pos += avail;
        return avail;
      }

      private int fillBuffer() throws IOException {
        if (channelClosed.get()) {
          return -1;
        }
        Win32NamedPipeBindings.resetEvent(readEvent);
        Win32NamedPipeBindings.initOverlapped(readOverlapped, readEvent);
        readBytesTransferred.set(ValueLayout.JAVA_INT, 0, 0);

        int ok =
            Win32NamedPipeBindings.readFile(
                readCallState,
                pipeHandle,
                readBuffer,
                BUFFER_SIZE,
                readBytesTransferred,
                readOverlapped);
        int readCount;
        if (ok != 0) {
          readCount = readBytesTransferred.get(ValueLayout.JAVA_INT, 0);
        } else {
          int err = Win32NamedPipeBindings.lastError(readCallState);
          if (err == Win32NamedPipeBindings.ERROR_BROKEN_PIPE
              || err == Win32NamedPipeBindings.ERROR_NO_DATA) {
            return -1;
          }
          if (err != Win32NamedPipeBindings.ERROR_IO_PENDING) {
            throw new IOException("ReadFile from named pipe failed (Win32 error " + err + ")");
          }
          int wait =
              Win32NamedPipeBindings.waitForMultipleObjects(
                  readCallState, 2, readWaitHandles, 0, Win32NamedPipeBindings.INFINITE);
          if (wait == Win32NamedPipeBindings.WAIT_OBJECT_0 + 1 || channelClosed.get()) {
            Win32NamedPipeBindings.cancelIoEx(pipeHandle, readOverlapped);
            return -1;
          }
          if (wait != Win32NamedPipeBindings.WAIT_OBJECT_0) {
            int waitErr = Win32NamedPipeBindings.lastError(readCallState);
            throw new IOException("ReadFile wait failed (Win32 error " + waitErr + ")");
          }
          int ovOk =
              Win32NamedPipeBindings.getOverlappedResult(
                  readCallState, pipeHandle, readOverlapped, readBytesTransferred, 1);
          if (ovOk == 0) {
            int ovErr = Win32NamedPipeBindings.lastError(readCallState);
            if (ovErr == Win32NamedPipeBindings.ERROR_BROKEN_PIPE
                || ovErr == Win32NamedPipeBindings.ERROR_NO_DATA
                || ovErr == Win32NamedPipeBindings.ERROR_OPERATION_ABORTED) {
              return -1;
            }
            throw new IOException(
                "ReadFile GetOverlappedResult failed (Win32 error " + ovErr + ")");
          }
          readCount = readBytesTransferred.get(ValueLayout.JAVA_INT, 0);
        }

        if (readCount <= 0) {
          return -1;
        }
        MemorySegment.copy(readBuffer, ValueLayout.JAVA_BYTE, 0, localBuf, 0, readCount);
        pos = 0;
        limit = readCount;
        return readCount;
      }
    }
  }
}
