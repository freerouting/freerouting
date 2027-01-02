package app.freerouting.cli.daemon.transport;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;

/**
 * Java 25 Foreign Function & Memory (FFM) bindings for Win32 overlapped Named Pipe APIs in {@code
 * kernel32.dll}.
 *
 * <p>Uses {@link Linker.Option#captureCallState(String...)} for thread-safe {@code GetLastError}
 * retrieval without JNI or third-party native dependencies.
 */
final class Win32NamedPipeBindings {

  static final MemorySegment INVALID_HANDLE_VALUE = MemorySegment.ofAddress(-1L);

  static final int PIPE_ACCESS_DUPLEX = 0x00000003;
  static final int FILE_FLAG_OVERLAPPED = 0x40000000;
  static final int FILE_FLAG_FIRST_PIPE_INSTANCE = 0x00080000;
  static final int PIPE_TYPE_BYTE = 0x00000000;
  static final int PIPE_READMODE_BYTE = 0x00000000;
  static final int PIPE_WAIT = 0x00000000;
  static final int PIPE_REJECT_REMOTE_CLIENTS = 0x00000008;

  static final int INFINITE = 0xFFFFFFFF;
  static final int WAIT_OBJECT_0 = 0;
  static final int WAIT_TIMEOUT = 0x00000102;

  static final int ERROR_BROKEN_PIPE = 109;
  static final int ERROR_NO_DATA = 232;
  static final int ERROR_PIPE_CONNECTED = 535;
  static final int ERROR_OPERATION_ABORTED = 995;
  static final int ERROR_IO_PENDING = 997;

  static final StructLayout OVERLAPPED_LAYOUT =
      MemoryLayout.structLayout(
          ValueLayout.ADDRESS.withName("Internal"),
          ValueLayout.ADDRESS.withName("InternalHigh"),
          ValueLayout.JAVA_INT.withName("Offset"),
          ValueLayout.JAVA_INT.withName("OffsetHigh"),
          ValueLayout.ADDRESS.withName("hEvent"));

  static final VarHandle OVERLAPPED_HEVENT =
      OVERLAPPED_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("hEvent"));

  static final StructLayout CAPTURE_STATE_LAYOUT = Linker.Option.captureStateLayout();
  private static final VarHandle CAPTURE_LAST_ERROR =
      CAPTURE_STATE_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("GetLastError"));

  private static final Linker LINKER = Linker.nativeLinker();
  private static final Linker.Option CAPTURE_OPTION =
      Linker.Option.captureCallState("GetLastError");

  private static final SymbolLookup KERNEL32 =
      SymbolLookup.libraryLookup("kernel32.dll", Arena.global());

  private static final MethodHandle CREATE_NAMED_PIPE_W =
      downcallCapture(
          "CreateNamedPipeW",
          FunctionDescriptor.of(
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS));

  private static final MethodHandle CONNECT_NAMED_PIPE =
      downcallCapture(
          "ConnectNamedPipe",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

  private static final MethodHandle DISCONNECT_NAMED_PIPE =
      downcallNoCapture(
          "DisconnectNamedPipe", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

  private static final MethodHandle READ_FILE =
      downcallCapture(
          "ReadFile",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS));

  private static final MethodHandle WRITE_FILE =
      downcallCapture(
          "WriteFile",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS));

  private static final MethodHandle FLUSH_FILE_BUFFERS =
      downcallNoCapture(
          "FlushFileBuffers", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

  private static final MethodHandle CREATE_EVENT_W =
      downcallCapture(
          "CreateEventW",
          FunctionDescriptor.of(
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS));

  private static final MethodHandle SET_EVENT =
      downcallNoCapture(
          "SetEvent", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

  private static final MethodHandle RESET_EVENT =
      downcallNoCapture(
          "ResetEvent", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

  private static final MethodHandle GET_OVERLAPPED_RESULT =
      downcallCapture(
          "GetOverlappedResult",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT));

  private static final MethodHandle WAIT_FOR_MULTIPLE_OBJECTS =
      downcallCapture(
          "WaitForMultipleObjects",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT));

  private static final MethodHandle CANCEL_IO_EX =
      downcallNoCapture(
          "CancelIoEx",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

  private static final MethodHandle CLOSE_HANDLE =
      downcallNoCapture(
          "CloseHandle", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

  private Win32NamedPipeBindings() {}

  private static MethodHandle downcallCapture(String name, FunctionDescriptor descriptor) {
    MemorySegment symbol =
        KERNEL32
            .find(name)
            .orElseThrow(() -> new UnsatisfiedLinkError("Missing kernel32 symbol: " + name));
    return LINKER.downcallHandle(symbol, descriptor, CAPTURE_OPTION);
  }

  private static MethodHandle downcallNoCapture(String name, FunctionDescriptor descriptor) {
    MemorySegment symbol =
        KERNEL32
            .find(name)
            .orElseThrow(() -> new UnsatisfiedLinkError("Missing kernel32 symbol: " + name));
    return LINKER.downcallHandle(symbol, descriptor);
  }

  static int lastError(MemorySegment callState) {
    return (int) CAPTURE_LAST_ERROR.get(callState, 0L);
  }

  static MemorySegment allocateWideString(Arena arena, String value) {
    byte[] utf16 = (value + "\0").getBytes(StandardCharsets.UTF_16LE);
    MemorySegment seg = arena.allocate(utf16.length, 2);
    seg.copyFrom(MemorySegment.ofArray(utf16));
    return seg;
  }

  static void initOverlapped(MemorySegment overlapped, MemorySegment eventHandle) {
    overlapped.fill((byte) 0);
    OVERLAPPED_HEVENT.set(overlapped, 0L, eventHandle);
  }

  static MemorySegment createNamedPipeW(
      MemorySegment callState,
      MemorySegment pipeName,
      int openMode,
      int pipeMode,
      int maxInstances,
      int outBufferSize,
      int inBufferSize,
      int defaultTimeOut) {
    try {
      return (MemorySegment)
          CREATE_NAMED_PIPE_W.invokeExact(
              callState,
              pipeName,
              openMode,
              pipeMode,
              maxInstances,
              outBufferSize,
              inBufferSize,
              defaultTimeOut,
              MemorySegment.NULL);
    } catch (Throwable t) {
      throw new RuntimeException("CreateNamedPipeW failed", t);
    }
  }

  static int connectNamedPipe(
      MemorySegment callState, MemorySegment namedPipeHandle, MemorySegment overlapped) {
    try {
      return (int) CONNECT_NAMED_PIPE.invokeExact(callState, namedPipeHandle, overlapped);
    } catch (Throwable t) {
      throw new RuntimeException("ConnectNamedPipe failed", t);
    }
  }

  static int disconnectNamedPipe(MemorySegment namedPipeHandle) {
    try {
      return (int) DISCONNECT_NAMED_PIPE.invokeExact(namedPipeHandle);
    } catch (Throwable t) {
      throw new RuntimeException("DisconnectNamedPipe failed", t);
    }
  }

  static int readFile(
      MemorySegment callState,
      MemorySegment fileHandle,
      MemorySegment buffer,
      int bytesToRead,
      MemorySegment bytesReadOut,
      MemorySegment overlapped) {
    try {
      return (int)
          READ_FILE.invokeExact(
              callState, fileHandle, buffer, bytesToRead, bytesReadOut, overlapped);
    } catch (Throwable t) {
      throw new RuntimeException("ReadFile failed", t);
    }
  }

  static int writeFile(
      MemorySegment callState,
      MemorySegment fileHandle,
      MemorySegment buffer,
      int bytesToWrite,
      MemorySegment bytesWrittenOut,
      MemorySegment overlapped) {
    try {
      return (int)
          WRITE_FILE.invokeExact(
              callState, fileHandle, buffer, bytesToWrite, bytesWrittenOut, overlapped);
    } catch (Throwable t) {
      throw new RuntimeException("WriteFile failed", t);
    }
  }

  static int flushFileBuffers(MemorySegment fileHandle) {
    try {
      return (int) FLUSH_FILE_BUFFERS.invokeExact(fileHandle);
    } catch (Throwable t) {
      throw new RuntimeException("FlushFileBuffers failed", t);
    }
  }

  static MemorySegment createManualResetEvent(MemorySegment callState) {
    try {
      return (MemorySegment)
          CREATE_EVENT_W.invokeExact(callState, MemorySegment.NULL, 1, 0, MemorySegment.NULL);
    } catch (Throwable t) {
      throw new RuntimeException("CreateEventW failed", t);
    }
  }

  static int setEvent(MemorySegment eventHandle) {
    try {
      return (int) SET_EVENT.invokeExact(eventHandle);
    } catch (Throwable t) {
      throw new RuntimeException("SetEvent failed", t);
    }
  }

  static int resetEvent(MemorySegment eventHandle) {
    try {
      return (int) RESET_EVENT.invokeExact(eventHandle);
    } catch (Throwable t) {
      throw new RuntimeException("ResetEvent failed", t);
    }
  }

  static int getOverlappedResult(
      MemorySegment callState,
      MemorySegment fileHandle,
      MemorySegment overlapped,
      MemorySegment bytesTransferredOut,
      int wait) {
    try {
      return (int)
          GET_OVERLAPPED_RESULT.invokeExact(
              callState, fileHandle, overlapped, bytesTransferredOut, wait);
    } catch (Throwable t) {
      throw new RuntimeException("GetOverlappedResult failed", t);
    }
  }

  static int waitForMultipleObjects(
      MemorySegment callState, int count, MemorySegment handles, int waitAll, int milliseconds) {
    try {
      return (int)
          WAIT_FOR_MULTIPLE_OBJECTS.invokeExact(callState, count, handles, waitAll, milliseconds);
    } catch (Throwable t) {
      throw new RuntimeException("WaitForMultipleObjects failed", t);
    }
  }

  static int cancelIoEx(MemorySegment fileHandle, MemorySegment overlapped) {
    try {
      return (int) CANCEL_IO_EX.invokeExact(fileHandle, overlapped);
    } catch (Throwable t) {
      throw new RuntimeException("CancelIoEx failed", t);
    }
  }

  static int closeHandle(MemorySegment objectHandle) {
    try {
      return (int) CLOSE_HANDLE.invokeExact(objectHandle);
    } catch (Throwable t) {
      throw new RuntimeException("CloseHandle failed", t);
    }
  }
}
