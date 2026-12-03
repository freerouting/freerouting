package app.freerouting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class McpStdioBridgeEncodingTest {

  @Test
  void writesUtf8EvenWhenStdoutUsesAnotherCharset() throws Exception {
    // A Windows console with a legacy code page: what System.out encodes with there.
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    PrintStream consoleOut = new PrintStream(bytes, true, Charset.forName("windows-1252"));
    String message = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"text\":\"héllo ✓ 測試\"}}";

    Freerouting.writeMcpStdioMessage(consoleOut, message);

    assertEquals(
        message + System.lineSeparator(), new String(bytes.toByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  void keepsEachMessageOnOneLine() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    Freerouting.writeMcpStdioMessage(bytes, "{\r\n  \"jsonrpc\": \"2.0\",\n  \"id\": 2\n}");

    assertEquals(
        "{  \"jsonrpc\": \"2.0\",  \"id\": 2}" + System.lineSeparator(),
        bytes.toString(StandardCharsets.UTF_8));
  }
}
