package app.freerouting.cli.daemon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.WINDOWS)
class WindowsNamedPipeServerTransportTest {

  private static final Gson GSON = new Gson();

  @Test
  void servesSequentialClientsAndSoftCancelOverWindowsNamedPipe() throws Exception {
    String pipeName = "freerouting-test-" + UUID.randomUUID();
    String fullPipePath = "\\\\.\\pipe\\" + pipeName;
    String dsn =
        Files.readString(
            TestFixtures.resolvePath("Issue508-DAC2020_bm01.dsn"), StandardCharsets.UTF_8);

    GlobalSettings settings = new GlobalSettings();
    settings.cliSettings.daemon = CliApplicationSettings.DaemonMode.PIPE;
    settings.cliSettings.daemonPipe = pipeName;
    settings.settingsMergerProtype = new SettingsMerger(new DefaultSettings());

    ExecutorService serverExec = Executors.newSingleThreadExecutor();
    Future<Integer> exitFuture = serverExec.submit(() -> DaemonRunner.run(settings, null, null));

    try {
      // Client 1: connect, ping, route with soft_cancel, then disconnect
      try (RandomAccessFile client1 = connectWithRetry(fullPipePath)) {
        JsonObject ready1 = JsonParser.parseString(readPipeLine(client1)).getAsJsonObject();
        assertEquals("ready", ready1.get("type").getAsString());
        assertEquals("pipe", ready1.get("transport").getAsString());

        writePipeLine(client1, "{\"type\":\"ping\",\"id\":\"p1\"}");
        JsonObject pong1 = JsonParser.parseString(readPipeLine(client1)).getAsJsonObject();
        assertEquals("pong", pong1.get("type").getAsString());
        assertEquals("p1", pong1.get("id").getAsString());

        JsonObject routeReq = new JsonObject();
        routeReq.addProperty("type", "route");
        routeReq.addProperty("id", "pipe-r1");
        JsonObject design = new JsonObject();
        design.addProperty("name", "bm01.dsn");
        design.addProperty("content_utf8", dsn);
        routeReq.add("design", design);
        routeReq.add(
            "settings",
            JsonParser.parseString(
                "{\"autorouter\":{\"max_passes\":50},\"optimizer\":{\"enabled\":false}}"));
        writePipeLine(client1, GSON.toJson(routeReq));

        boolean sentCancel = false;
        JsonObject result = null;
        while (result == null) {
          JsonObject msg = JsonParser.parseString(readPipeLine(client1)).getAsJsonObject();
          String type = msg.get("type").getAsString();
          if (!sentCancel && "progress".equals(type)) {
            writePipeLine(
                client1, "{\"type\":\"soft_cancel\",\"id\":\"c1\",\"target_id\":\"pipe-r1\"}");
            sentCancel = true;
          } else if ("result".equals(type)) {
            result = msg;
          }
        }
        assertEquals("cancelled", result.get("status").getAsString());
        assertEquals("soft", result.get("cancel_mode").getAsString());
        assertTrue(result.has("outputs"));
      }

      // Client 2: reconnect to the same pipe server, ping, and shut down
      try (RandomAccessFile client2 = connectWithRetry(fullPipePath)) {
        JsonObject ready2 = JsonParser.parseString(readPipeLine(client2)).getAsJsonObject();
        assertEquals("ready", ready2.get("type").getAsString());

        writePipeLine(client2, "{\"type\":\"shutdown\",\"id\":\"s1\"}");
        JsonObject ack = JsonParser.parseString(readPipeLine(client2)).getAsJsonObject();
        assertEquals("ack", ack.get("type").getAsString());
        assertEquals("shutdown", ack.get("command").getAsString());
        assertTrue(ack.get("accepted").getAsBoolean());
      }

      assertEquals(0, exitFuture.get(15, TimeUnit.SECONDS));
    } finally {
      serverExec.shutdownNow();
    }
  }

  @Test
  void exitsPipeDaemonAfterIdleAcceptTimeout() throws Exception {
    String pipeName = "freerouting-idle-" + UUID.randomUUID();
    GlobalSettings settings = new GlobalSettings();
    settings.cliSettings.daemon = CliApplicationSettings.DaemonMode.PIPE;
    settings.cliSettings.daemonPipe = pipeName;
    settings.cliSettings.daemonIdleTimeoutSeconds = 1;
    settings.settingsMergerProtype = new SettingsMerger(new DefaultSettings());

    long startMs = System.currentTimeMillis();
    int exitCode = DaemonRunner.run(settings, null, null);
    long elapsedMs = System.currentTimeMillis() - startMs;

    assertEquals(0, exitCode);
    assertTrue(elapsedMs >= 800L && elapsedMs < 10_000L, "elapsedMs=" + elapsedMs);
  }

  @Test
  void exitsPipeDaemonImmediatelyWhenParentPidIsNotAlive() throws Exception {
    Process deadProcess = new ProcessBuilder("cmd.exe", "/c", "exit", "0").start();
    assertTrue(deadProcess.waitFor(5, TimeUnit.SECONDS));

    String pipeName = "freerouting-dead-parent-" + UUID.randomUUID();
    GlobalSettings settings = new GlobalSettings();
    settings.cliSettings.daemon = CliApplicationSettings.DaemonMode.PIPE;
    settings.cliSettings.daemonPipe = pipeName;
    settings.cliSettings.daemonParentPid = deadProcess.pid();
    settings.settingsMergerProtype = new SettingsMerger(new DefaultSettings());

    assertEquals(0, DaemonRunner.run(settings, null, null));
  }

  private static RandomAccessFile connectWithRetry(String pipePath) throws Exception {
    long deadline = System.currentTimeMillis() + 10_000L;
    while (true) {
      try {
        return new RandomAccessFile(pipePath, "rw");
      } catch (Exception e) {
        if (System.currentTimeMillis() >= deadline) {
          throw e;
        }
        Thread.sleep(50);
      }
    }
  }

  private static void writePipeLine(RandomAccessFile pipe, String line) throws Exception {
    pipe.write((line + "\n").getBytes(StandardCharsets.UTF_8));
  }

  private static String readPipeLine(RandomAccessFile pipe) throws Exception {
    ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
    while (true) {
      int b = pipe.read();
      assertTrue(b >= 0, "Pipe closed unexpectedly");
      if (b == '\n') {
        return baos.toString(StandardCharsets.UTF_8);
      }
      if (b != '\r') {
        baos.write(b);
      }
    }
  }
}
