package app.freerouting.cli.daemon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.cli.daemon.transport.StdioServerTransport;
import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DaemonConnectionSessionTest {

  private static final Gson GSON = new Gson();

  private static GlobalSettings createDaemonSettings() {
    GlobalSettings settings = new GlobalSettings();
    settings.cliSettings.daemon = CliApplicationSettings.DaemonMode.STDIO;
    settings.pluginSettings.checkForUpdates = false;
    settings.settingsMergerProtype = new SettingsMerger(new DefaultSettings());
    return settings;
  }

  private static String readBm01Dsn() throws Exception {
    return Files.readString(
        TestFixtures.resolvePath("Issue508-DAC2020_bm01.dsn"), StandardCharsets.UTF_8);
  }

  @Test
  void supportsMultiRequestReuseDrcCheckpointsScopeAndErrorIsolationOverStdio() throws Exception {
    String dsn = readBm01Dsn();

    try (PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 256 * 1024);
        PipedOutputStream serverOutPipe = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOutPipe, 256 * 1024);
        PrintStream serverOut = new PrintStream(serverOutPipe, true, StandardCharsets.UTF_8);
        PrintStream clientWriter =
            new PrintStream(clientToServerOut, true, StandardCharsets.UTF_8);
        BufferedReader clientReader =
            new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8))) {

      ExecutorService serverExec = Executors.newSingleThreadExecutor();
      Future<Integer> exitFuture =
          serverExec.submit(() -> DaemonRunner.run(createDaemonSettings(), serverIn, serverOut));

      // 1. Handshake
      JsonObject ready = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("ready", ready.get("type").getAsString());
      assertEquals("stdio", ready.get("transport").getAsString());

      // 2. Ping
      clientWriter.println("{\"type\":\"ping\",\"id\":\"p1\"}");
      JsonObject pong = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("pong", pong.get("type").getAsString());
      assertEquals("p1", pong.get("id").getAsString());
      assertFalse(pong.get("busy").getAsBoolean());

      // 3. Error isolation: malformed JSON + corrupt DSN
      clientWriter.println("{not valid json");
      JsonObject err1 = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("error", err1.get("type").getAsString());
      assertEquals("INVALID_JSON", err1.get("code").getAsString());

      clientWriter.println(
          "{\"type\":\"route\",\"id\":\"bad-dsn\",\"design\":{\"name\":\"bad.dsn\",\"content_utf8\":\"not a dsn\"}}");
      JsonObject err2 = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("error", err2.get("type").getAsString());
      assertEquals("bad-dsn", err2.get("id").getAsString());
      assertEquals("SESSION_SETUP_FAILED", err2.get("code").getAsString());

      // 4. First route request with progress + checkpoints
      JsonObject route1 = new JsonObject();
      route1.addProperty("type", "route");
      route1.addProperty("id", "r1");
      JsonObject design1 = new JsonObject();
      design1.addProperty("name", "bm01.dsn");
      design1.addProperty("content_utf8", dsn);
      route1.add("design", design1);
      route1.add(
          "settings",
          JsonParser.parseString(
              "{\"autorouter\":{\"max_passes\":1},\"optimizer\":{\"enabled\":false}}"));
      route1.add(
          "options",
          JsonParser.parseString(
              "{\"output_format\":\"ses\",\"run_drc\":true,\"emit_progress\":true,\"emit_checkpoints\":true}"));
      clientWriter.println(GSON.toJson(route1));

      List<JsonObject> r1Events = readUntilResult(clientReader, "r1");
      assertTrue(
          r1Events.stream().anyMatch(e -> "progress".equals(e.get("type").getAsString())),
          "Expected progress frames during route1");
      assertTrue(
          r1Events.stream()
              .anyMatch(
                  e ->
                      "progress".equals(e.get("type").getAsString())
                          && e.has("vias")
                          && e.has("trace_length_mm")),
          "Expected vias and trace_length_mm on board_updated progress frames");
      assertTrue(
          r1Events.stream().anyMatch(e -> "checkpoint".equals(e.get("type").getAsString())),
          "Expected at least one checkpoint frame during route1");
      JsonObject r1Result = r1Events.getLast();
      assertEquals("result", r1Result.get("type").getAsString());
      assertEquals("route", r1Result.get("command").getAsString());
      assertTrue(r1Result.has("vias"));
      assertTrue(r1Result.has("trace_length_mm"));
      assertTrue(r1Result.has("outputs"));
      String ses1 =
          r1Result
              .getAsJsonObject("outputs")
              .getAsJsonObject("ses")
              .get("content_utf8")
              .getAsString();
      assertTrue(ses1.contains("(session"), "Expected valid SES output");

      // 5. Second route request (with RoutingScope) reusing the same daemon process
      JsonObject route2 = new JsonObject();
      route2.addProperty("type", "route");
      route2.addProperty("id", "r2");
      route2.add("design", design1);
      route2.add(
          "settings",
          JsonParser.parseString(
              "{\"autorouter\":{\"max_passes\":1},\"optimizer\":{\"enabled\":false}}"));
      route2.add(
          "routing_scope",
          JsonParser.parseString(
              "{\"include_net_names\":[\"GND\"],\"lock_unscoped_traces\":true}"));
      route2.add(
          "options",
          JsonParser.parseString(
              "{\"output_format\":\"ses\",\"run_drc\":false,\"emit_progress\":false,\"emit_checkpoints\":false}"));
      clientWriter.println(GSON.toJson(route2));

      List<JsonObject> r2Events = readUntilResult(clientReader, "r2");
      assertEquals(1, r2Events.size(), "Only result expected when progress/checkpoints disabled");
      assertEquals("result", r2Events.getFirst().get("type").getAsString());

      // 6. DRC request on the same daemon
      JsonObject drcReq = new JsonObject();
      drcReq.addProperty("type", "drc");
      drcReq.addProperty("id", "d1");
      drcReq.add("design", design1);
      clientWriter.println(GSON.toJson(drcReq));

      JsonObject drcRes = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("result", drcRes.get("type").getAsString());
      assertEquals("drc", drcRes.get("command").getAsString());
      assertEquals("completed", drcRes.get("status").getAsString());
      assertNotNull(drcRes.getAsJsonObject("report"));

      // 7. Clean shutdown
      clientWriter.println("{\"type\":\"shutdown\",\"id\":\"s1\"}");
      JsonObject shutdownAck = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("ack", shutdownAck.get("type").getAsString());
      assertEquals("shutdown", shutdownAck.get("command").getAsString());
      assertTrue(shutdownAck.get("accepted").getAsBoolean());

      assertEquals(0, exitFuture.get(10, TimeUnit.SECONDS));
      serverExec.shutdownNow();
    }
  }

  @Test
  void supportsMidRunSoftCancelWithCheckpointOutputAndHardCancel() throws Exception {
    String dsn = readBm01Dsn();

    try (PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 256 * 1024);
        PipedOutputStream serverOutPipe = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOutPipe, 256 * 1024);
        PrintStream serverOut = new PrintStream(serverOutPipe, true, StandardCharsets.UTF_8);
        PrintStream clientWriter =
            new PrintStream(clientToServerOut, true, StandardCharsets.UTF_8);
        BufferedReader clientReader =
            new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8));
        StdioServerTransport transport = new StdioServerTransport(serverIn, serverOut)) {

      var channel = transport.acceptNext();
      DaemonConnectionSession session =
          new DaemonConnectionSession(
              createDaemonSettings(), channel, transport.transportName(), 64 * 1024 * 1024);

      ExecutorService exec = Executors.newSingleThreadExecutor();
      Future<Boolean> sessionFuture = exec.submit(session::run);

      assertEquals(
          "ready",
          JsonParser.parseString(clientReader.readLine())
              .getAsJsonObject()
              .get("type")
              .getAsString());

      // Soft cancel mid-run
      JsonObject softRoute = new JsonObject();
      softRoute.addProperty("type", "route");
      softRoute.addProperty("id", "soft-1");
      JsonObject design = new JsonObject();
      design.addProperty("name", "bm01.dsn");
      design.addProperty("content_utf8", dsn);
      softRoute.add("design", design);
      softRoute.add(
          "settings",
          JsonParser.parseString(
              "{\"autorouter\":{\"max_passes\":50},\"optimizer\":{\"enabled\":false}}"));
      clientWriter.println(GSON.toJson(softRoute));

      // Wait for first progress frame then issue soft_cancel
      boolean sentSoftCancel = false;
      JsonObject softResult = null;
      JsonObject softAck = null;
      while (softResult == null) {
        String line = clientReader.readLine();
        assertNotNull(line);
        JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
        String type = msg.get("type").getAsString();
        if (!sentSoftCancel && "progress".equals(type)) {
          clientWriter.println(
              "{\"type\":\"soft_cancel\",\"id\":\"c-soft\",\"target_id\":\"soft-1\"}");
          sentSoftCancel = true;
        } else if ("ack".equals(type)) {
          softAck = msg;
        } else if ("result".equals(type)) {
          softResult = msg;
        }
      }
      assertNotNull(softAck);
      assertTrue(softAck.get("accepted").getAsBoolean());
      assertEquals("cancelled", softResult.get("status").getAsString());
      assertEquals("soft", softResult.get("cancel_mode").getAsString());
      assertTrue(
          softResult.has("outputs") && softResult.getAsJsonObject("outputs").has("ses"),
          "Soft cancel must serialize best routed checkpoint SES");

      // Hard cancel mid-run
      JsonObject hardRoute = new JsonObject();
      hardRoute.addProperty("type", "route");
      hardRoute.addProperty("id", "hard-1");
      hardRoute.add("design", design);
      hardRoute.add(
          "settings",
          JsonParser.parseString(
              "{\"autorouter\":{\"max_passes\":50},\"optimizer\":{\"enabled\":false}}"));
      clientWriter.println(GSON.toJson(hardRoute));

      boolean sentHardCancel = false;
      JsonObject hardResult = null;
      JsonObject hardAck = null;
      while (hardResult == null) {
        String line = clientReader.readLine();
        assertNotNull(line);
        JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
        String type = msg.get("type").getAsString();
        if (!sentHardCancel && "progress".equals(type)) {
          clientWriter.println(
              "{\"type\":\"hard_cancel\",\"id\":\"c-hard\",\"target_id\":\"hard-1\"}");
          sentHardCancel = true;
        } else if ("ack".equals(type)) {
          hardAck = msg;
        } else if ("result".equals(type)) {
          hardResult = msg;
        }
      }
      assertNotNull(hardAck);
      assertTrue(hardAck.get("accepted").getAsBoolean());
      assertEquals("cancelled", hardResult.get("status").getAsString());
      assertEquals("hard", hardResult.get("cancel_mode").getAsString());
      assertFalse(hardResult.has("outputs"), "Hard cancel must not emit final SES outputs");

      // Close stdin to test EOF exit
      clientWriter.close();
      assertFalse(sessionFuture.get(10, TimeUnit.SECONDS));
      exec.shutdownNow();
    }
  }

  @Test
  void supportsPauseResumeBusyRejectionKiCadJsonCheckpointsAndFrameSizeLimit() throws Exception {
    String dsn = readBm01Dsn();

    // 1. Frame size limit test (maxFrameBytes = 256)
    try (PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 64 * 1024);
        PipedOutputStream serverOutPipe = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOutPipe, 64 * 1024);
        PrintStream serverOut = new PrintStream(serverOutPipe, true, StandardCharsets.UTF_8);
        PrintStream clientWriter =
            new PrintStream(clientToServerOut, true, StandardCharsets.UTF_8);
        BufferedReader clientReader =
            new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8));
        StdioServerTransport transport = new StdioServerTransport(serverIn, serverOut)) {

      var channel = transport.acceptNext();
      DaemonConnectionSession session =
          new DaemonConnectionSession(
              createDaemonSettings(), channel, transport.transportName(), 256);

      ExecutorService exec = Executors.newSingleThreadExecutor();
      Future<Boolean> sessionFuture = exec.submit(session::run);

      assertEquals(
          "ready",
          JsonParser.parseString(clientReader.readLine())
              .getAsJsonObject()
              .get("type")
              .getAsString());

      clientWriter.println("{\"type\":\"ping\",\"pad\":\"" + "x".repeat(300) + "\"}");
      JsonObject tooLarge = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("error", tooLarge.get("type").getAsString());
      assertEquals("FRAME_TOO_LARGE", tooLarge.get("code").getAsString());

      clientWriter.println("{\"type\":\"ping\",\"id\":\"after-oversize\"}");
      JsonObject pong = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("pong", pong.get("type").getAsString());
      assertEquals("after-oversize", pong.get("id").getAsString());

      clientWriter.close();
      assertFalse(sessionFuture.get(10, TimeUnit.SECONDS));
      exec.shutdownNow();
    }

    // 2. Pause/Resume, BUSY rejection, and KiCad JSON checkpoints/outputs
    try (PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 256 * 1024);
        PipedOutputStream serverOutPipe = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOutPipe, 256 * 1024);
        PrintStream serverOut = new PrintStream(serverOutPipe, true, StandardCharsets.UTF_8);
        PrintStream clientWriter =
            new PrintStream(clientToServerOut, true, StandardCharsets.UTF_8);
        BufferedReader clientReader =
            new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8));
        StdioServerTransport transport = new StdioServerTransport(serverIn, serverOut)) {

      var channel = transport.acceptNext();
      DaemonConnectionSession session =
          new DaemonConnectionSession(
              createDaemonSettings(), channel, transport.transportName(), 64 * 1024 * 1024);

      ExecutorService exec = Executors.newSingleThreadExecutor();
      Future<Boolean> sessionFuture = exec.submit(session::run);

      assertEquals(
          "ready",
          JsonParser.parseString(clientReader.readLine())
              .getAsJsonObject()
              .get("type")
              .getAsString());

      JsonObject routeReq = new JsonObject();
      routeReq.addProperty("type", "route");
      routeReq.addProperty("id", "pause-job");
      JsonObject design = new JsonObject();
      design.addProperty("name", "bm01.dsn");
      design.addProperty("content_utf8", dsn);
      routeReq.add("design", design);
      routeReq.add(
          "settings",
          JsonParser.parseString(
              "{\"autorouter\":{\"max_passes\":5},\"optimizer\":{\"enabled\":false}}"));
      routeReq.add(
          "options",
          JsonParser.parseString(
              "{\"output_format\":\"kicad_json\",\"checkpoint_format\":\"kicad_json\",\"run_drc\":false,\"emit_progress\":true,\"emit_checkpoints\":true}"));
      clientWriter.println(GSON.toJson(routeReq));

      boolean sentPause = false;
      boolean sawPauseAck = false;
      boolean sawPausedPong = false;
      boolean sawBusyError = false;
      boolean sawKiCadCheckpoint = false;
      JsonObject finalResult = null;
      while (finalResult == null) {
        String line = clientReader.readLine();
        assertNotNull(line);
        JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
        String type = msg.get("type").getAsString();
        if (!sentPause && "progress".equals(type)) {
          // Concurrent route must be rejected with BUSY
          clientWriter.println(
              "{\"type\":\"route\",\"id\":\"busy-1\",\"design\":{\"name\":\"b.dsn\",\"content_utf8\":\"x\"}}");
          clientWriter.println("{\"type\":\"pause\",\"id\":\"pa1\",\"target_id\":\"pause-job\"}");
          sentPause = true;
        } else if ("error".equals(type) && "busy-1".equals(msg.get("id").getAsString())) {
          assertEquals("BUSY", msg.get("code").getAsString());
          sawBusyError = true;
        } else if ("ack".equals(type) && "pa1".equals(msg.get("id").getAsString())) {
          assertTrue(msg.get("accepted").getAsBoolean());
          sawPauseAck = true;
          clientWriter.println("{\"type\":\"ping\",\"id\":\"p-paused\"}");
        } else if ("pong".equals(type) && "p-paused".equals(msg.get("id").getAsString())) {
          assertTrue(msg.get("busy").getAsBoolean());
          assertTrue(msg.get("paused").getAsBoolean());
          sawPausedPong = true;
          clientWriter.println("{\"type\":\"resume\",\"id\":\"re1\",\"target_id\":\"pause-job\"}");
        } else if ("checkpoint".equals(type)) {
          assertEquals("kicad_json", msg.get("format").getAsString());
          assertTrue(msg.get("content_utf8").getAsString().contains("{"));
          sawKiCadCheckpoint = true;
        } else if ("result".equals(type)) {
          finalResult = msg;
        }
      }

      assertTrue(sawBusyError, "Expected BUSY error for concurrent route");
      assertTrue(sawPauseAck, "Expected accepted pause ack");
      assertTrue(sawPausedPong, "Expected pong with paused=true");
      assertTrue(sawKiCadCheckpoint, "Expected kicad_json checkpoint frame");
      assertTrue(
          finalResult.has("outputs") && finalResult.getAsJsonObject("outputs").has("kicad_json"),
          "Expected kicad_json output");

      clientWriter.println("{\"type\":\"shutdown\",\"id\":\"s2\"}");
      JsonObject shutdownAck = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("shutdown", shutdownAck.get("command").getAsString());
      assertTrue(sessionFuture.get(10, TimeUnit.SECONDS));
      exec.shutdownNow();
    }
  }

  @Test
  void supportsGetSchemaFusionScrAndKiCadJsonWithSidecarsOverStdio() throws Exception {
    String dsn = readBm01Dsn();

    try (PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 256 * 1024);
        PipedOutputStream serverOutPipe = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOutPipe, 256 * 1024);
        PrintStream serverOut = new PrintStream(serverOutPipe, true, StandardCharsets.UTF_8);
        PrintStream clientWriter =
            new PrintStream(clientToServerOut, true, StandardCharsets.UTF_8);
        BufferedReader clientReader =
            new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8))) {

      ExecutorService exec = Executors.newSingleThreadExecutor();
      Future<Integer> exitFuture =
          exec.submit(() -> DaemonRunner.run(createDaemonSettings(), serverIn, serverOut));

      JsonObject ready = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("ready", ready.get("type").getAsString());
      String caps = ready.getAsJsonArray("capabilities").toString();
      assertTrue(caps.contains("schema"));
      assertTrue(caps.contains("fusion_scr"));
      assertTrue(caps.contains("update_check"));

      // 1. get_schema
      clientWriter.println("{\"type\":\"get_schema\",\"id\":\"schema-1\"}");
      JsonObject schemaResp = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("schema", schemaResp.get("type").getAsString());
      assertEquals("schema-1", schemaResp.get("id").getAsString());
      assertTrue(
          schemaResp
              .getAsJsonObject("router_settings_schema")
              .getAsJsonObject("properties")
              .has("autorouter"));
      assertTrue(
          schemaResp
              .getAsJsonObject("plugin_settings_schema")
              .getAsJsonObject("properties")
              .has("cli_path"));

      // 2. fusion_scr output format
      JsonObject fusionReq = new JsonObject();
      fusionReq.addProperty("type", "route");
      fusionReq.addProperty("id", "fusion-1");
      JsonObject design1 = new JsonObject();
      design1.addProperty("name", "bm01.dsn");
      design1.addProperty("content_utf8", dsn);
      fusionReq.add("design", design1);
      fusionReq.add(
          "settings",
          JsonParser.parseString(
              "{\"fanout\":{\"enabled\":false},\"optimizer\":{\"enabled\":false},\"autorouter\":{\"max_passes\":1,\"max_items\":5}}"));
      fusionReq.add(
          "options",
          JsonParser.parseString(
              "{\"output_format\":\"fusion_scr\",\"emit_checkpoints\":false,\"run_drc\":false}"));
      clientWriter.println(GSON.toJson(fusionReq));

      List<JsonObject> fusionEvents = readUntilResult(clientReader, "fusion-1");
      JsonObject fusionResult = fusionEvents.get(fusionEvents.size() - 1);
      assertEquals("incomplete", fusionResult.get("status").getAsString());
      assertTrue(fusionResult.getAsJsonObject("outputs").has("fusion_scr"));
      String scrContent =
          fusionResult
              .getAsJsonObject("outputs")
              .getAsJsonObject("fusion_scr")
              .get("content_utf8")
              .getAsString();
      assertTrue(scrContent.contains("GRID ") || scrContent.contains("WIRE "));

      // 3. kicad_json + .kicad_pro + .kicad_dru sidecars
      String kicadJson =
          """
          {
            "designName": "SidecarTest",
            "unit": "MM",
            "resolution": 1000.0,
            "layers": [
              {"index": 0, "name": "F.Cu", "type": "signal"},
              {"index": 1, "name": "B.Cu", "type": "signal"}
            ],
            "netClasses": [
              {"name": "Default", "clearance": 0.2, "traceWidth": 0.25, "viaDiameter": 0.6, "viaDrill": 0.3, "netNames": ["SIG1"]}
            ],
            "nets": [{"id": 1, "name": "SIG1", "className": "Default", "containsPlane": false}],
            "outline": {
              "corners": [{"x": 0.0, "y": 0.0}, {"x": 20.0, "y": 0.0}, {"x": 20.0, "y": 20.0}, {"x": 0.0, "y": 20.0}],
              "clearance": 0.25
            },
            "components": [
              {
                "reference": "R1",
                "position": {"x": 5.0, "y": 10.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "pads": [{"name": "1", "netName": "SIG1", "shape": "rect", "size": {"x": 1.0, "y": 1.0}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]
              },
              {
                "reference": "R2",
                "position": {"x": 15.0, "y": 10.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "pads": [{"name": "1", "netName": "SIG1", "shape": "rect", "size": {"x": 1.0, "y": 1.0}, "offset": {"x": 0.0, "y": 0.0}, "layers": ["F.Cu"]}]
              }
            ],
            "traces": [],
            "vias": [],
            "conductionAreas": []
          }
          """;
      String kicadPro =
          "{\"board\":{\"design_settings\":{\"rules\":{\"min_copper_edge_clearance\":0.3,\"min_track_width\":0.2}}}}";
      String kicadDru = "(version 1)\n(rule \"MinClear\" (constraint clearance (min 0.22mm)))\n";

      JsonObject kicadReq = new JsonObject();
      kicadReq.addProperty("type", "route");
      kicadReq.addProperty("id", "kicad-1");
      JsonObject kDesign = new JsonObject();
      kDesign.addProperty("name", "sidecar.json");
      kDesign.addProperty("content_utf8", kicadJson);
      kicadReq.add("design", kDesign);
      JsonObject kPro = new JsonObject();
      kPro.addProperty("name", "sidecar.kicad_pro");
      kPro.addProperty("content_utf8", kicadPro);
      kicadReq.add("kicad_project", kPro);
      JsonObject kDru = new JsonObject();
      kDru.addProperty("name", "sidecar.kicad_dru");
      kDru.addProperty("content_utf8", kicadDru);
      kicadReq.add("kicad_design_rules", kDru);
      kicadReq.add(
          "settings",
          JsonParser.parseString(
              "{\"fanout\":{\"enabled\":false},\"optimizer\":{\"enabled\":false},\"autorouter\":{\"max_passes\":2}}"));
      clientWriter.println(GSON.toJson(kicadReq));

      List<JsonObject> kicadEvents = readUntilResult(clientReader, "kicad-1");
      JsonObject kicadResult = kicadEvents.get(kicadEvents.size() - 1);
      assertEquals("completed", kicadResult.get("status").getAsString());
      assertTrue(kicadResult.get("completed").getAsBoolean());
      assertEquals(0, kicadResult.get("unrouted_connections").getAsInt());
      assertTrue(kicadResult.getAsJsonObject("outputs").has("kicad_json"));

      clientWriter.println("{\"type\":\"shutdown\",\"id\":\"s3\"}");
      JsonObject shutdownAck = JsonParser.parseString(clientReader.readLine()).getAsJsonObject();
      assertEquals("shutdown", shutdownAck.get("command").getAsString());
      assertEquals(0, exitFuture.get(10, TimeUnit.SECONDS));
      exec.shutdownNow();
    }
  }

  private static List<JsonObject> readUntilResult(BufferedReader reader, String expectedId)
      throws Exception {
    List<JsonObject> events = new ArrayList<>();
    while (true) {
      String line = reader.readLine();
      assertNotNull(line, "Stream ended before result for " + expectedId);
      JsonObject obj = JsonParser.parseString(line).getAsJsonObject();
      assertEquals(expectedId, obj.get("id").getAsString());
      events.add(obj);
      if ("result".equals(obj.get("type").getAsString())) {
        return events;
      }
    }
  }
}
