package app.freerouting.cli.daemon.transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Shared byte-counted UTF-8 line reader that enforces a maximum frame byte limit and drains
 * oversized frames to the next newline so the stream stays aligned.
 */
public final class Utf8LineReader {

  private Utf8LineReader() {}

  /**
   * Reads a single CR/LF-terminated UTF-8 line from {@code in}.
   *
   * @param in source stream
   * @param maxBytes maximum allowed bytes per line (excluding trailing LF)
   * @return decoded line, or {@code null} if EOF is reached before any byte is read
   * @throws FrameTooLargeException if the line exceeds {@code maxBytes}
   * @throws IOException if reading from {@code in} fails
   */
  public static String readLine(InputStream in, int maxBytes) throws IOException {
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("maxBytes must be positive");
    }

    ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
    boolean tooLarge = false;

    while (true) {
      int b = in.read();
      if (b < 0) {
        if (tooLarge) {
          throw new FrameTooLargeException(maxBytes);
        }
        if (buffer.size() == 0) {
          return null;
        }
        return decodeTrimmedCr(buffer.toByteArray());
      }
      if (b == '\n') {
        if (tooLarge) {
          throw new FrameTooLargeException(maxBytes);
        }
        return decodeTrimmedCr(buffer.toByteArray());
      }
      if (!tooLarge) {
        if (buffer.size() >= maxBytes) {
          tooLarge = true;
          buffer.reset();
        } else {
          buffer.write(b);
        }
      }
    }
  }

  private static String decodeTrimmedCr(byte[] bytes) {
    int len = bytes.length;
    if (len > 0 && bytes[len - 1] == '\r') {
      len--;
    }
    return new String(bytes, 0, len, StandardCharsets.UTF_8);
  }
}
