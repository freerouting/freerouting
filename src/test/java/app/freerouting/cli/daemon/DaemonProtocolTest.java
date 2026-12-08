package app.freerouting.cli.daemon;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DaemonProtocolTest {

  @Test
  void parsesPingCancelAndShutdownCommands() throws Exception {
    var ping =
        assertInstanceOf(
            DaemonProtocol.PingCommand.class,
            DaemonProtocol.parseCommand("{\"type\":\"ping\",\"id\":\"p1\"}"));
    assertEquals("p1", ping.id());

    var soft =
        assertInstanceOf(
            DaemonProtocol.CancelCommand.class,
            DaemonProtocol.parseCommand(
                "{\"type\":\"soft_cancel\",\"id\":\"c1\",\"target_id\":\"j1\"}"));
    assertFalse(soft.hard());
    assertEquals("j1", soft.targetId());

    var hard =
        assertInstanceOf(
            DaemonProtocol.CancelCommand.class,
            DaemonProtocol.parseCommand("{\"type\":\"hard_cancel\",\"id\":\"c2\"}"));
    assertTrue(hard.hard());

    var shutdownSoft =
        assertInstanceOf(
            DaemonProtocol.ShutdownCommand.class,
            DaemonProtocol.parseCommand(
                "{\"type\":\"shutdown\",\"id\":\"s1\",\"cancel_mode\":\"soft\"}"));
    assertFalse(shutdownSoft.hardCancel());

    var pause =
        assertInstanceOf(
            DaemonProtocol.PauseCommand.class,
            DaemonProtocol.parseCommand(
                "{\"type\":\"pause\",\"id\":\"pa1\",\"target_id\":\"j1\"}"));
    assertEquals("pa1", pause.id());
    assertEquals("j1", pause.targetId());

    var resume =
        assertInstanceOf(
            DaemonProtocol.ResumeCommand.class,
            DaemonProtocol.parseCommand(
                "{\"type\":\"resume\",\"id\":\"re1\",\"target_id\":\"j1\"}"));
    assertEquals("re1", resume.id());
    assertEquals("j1", resume.targetId());
  }

  @Test
  void parsesRouteCommandWithBase64ScopeSettingsAndOptions() throws Exception {
    String b64 = Base64.getEncoder().encodeToString("(pcb test)".getBytes(StandardCharsets.UTF_8));
    String json =
        """
        {
          "type": "route",
          "id": "r1",
          "design": { "name": "board.dsn", "content_base64": "%s" },
          "settings": { "autorouter": { "max_passes": 3 }, "optimizer": { "enabled": false } },
          "routing_scope": {
            "include_net_names": ["SDA", "SCL"],
            "include_component_refs": ["U1"],
            "lock_unscoped_traces": false
          },
          "options": {
            "output_format": "ses",
            "checkpoint_format": "kicad_json",
            "encoding": "base64",
            "run_drc": false,
            "emit_progress": true,
            "emit_checkpoints": false
          }
        }
        """
            .formatted(b64)
            .replace("\n", " ");

    var route =
        assertInstanceOf(DaemonProtocol.RouteCommand.class, DaemonProtocol.parseCommand(json));
    assertEquals("r1", route.id());
    assertEquals("board.dsn", route.design().name());
    assertArrayEquals("(pcb test)".getBytes(StandardCharsets.UTF_8), route.design().bytes());
    assertNotNull(route.settings());
    assertEquals(3, route.settings().autorouter.maxPasses);
    assertEquals(Boolean.FALSE, route.settings().optimizer.enabled);
    assertNotNull(route.routingScope());
    assertEquals(Set.of("SDA", "SCL"), route.routingScope().includeNetNames());
    assertEquals(Set.of("U1"), route.routingScope().includeComponentRefs());
    assertFalse(route.routingScope().lockUnscopedTraces());
    assertEquals("ses", route.options().outputFormat());
    assertEquals("kicad_json", route.options().checkpointFormat());
    assertEquals("base64", route.options().encoding());
    assertFalse(route.options().runDrc());
    assertTrue(route.options().emitProgress());
    assertFalse(route.options().emitCheckpoints());
  }

  @Test
  void rejectsMalformedOrInvalidRequestsWithStructuredErrorCodes() {
    var ex1 =
        assertThrows(
            DaemonProtocol.ProtocolException.class, () -> DaemonProtocol.parseCommand("{bad json"));
    assertEquals("INVALID_JSON", ex1.code());

    var ex2 =
        assertThrows(
            DaemonProtocol.ProtocolException.class,
            () -> DaemonProtocol.parseCommand("{\"type\":\"bogus\",\"id\":\"x\"}"));
    assertEquals("UNKNOWN_COMMAND", ex2.code());
    assertEquals("x", ex2.requestId());

    var ex3 =
        assertThrows(
            DaemonProtocol.ProtocolException.class,
            () -> DaemonProtocol.parseCommand("{\"type\":\"route\",\"id\":\"r2\"}"));
    assertEquals("INVALID_REQUEST", ex3.code());
    assertEquals("r2", ex3.requestId());

    var ex4 =
        assertThrows(
            DaemonProtocol.ProtocolException.class,
            () ->
                DaemonProtocol.parseCommand(
                    "{\"type\":\"route\",\"id\":\"r3\",\"design\":{\"content_utf8\":\"a\",\"content_base64\":\"YQ==\"}}"));
    assertEquals("INVALID_REQUEST", ex4.code());
  }

  @Test
  void serializesReadyAndAckFramesAsSingleLineJson() {
    String ready = DaemonProtocol.readyFrame("stdio");
    assertFalse(ready.contains("\n"));
    JsonObject readyObj = JsonParser.parseString(ready).getAsJsonObject();
    assertEquals("ready", readyObj.get("type").getAsString());
    assertEquals(1, readyObj.get("protocol_version").getAsInt());
    assertEquals("stdio", readyObj.get("transport").getAsString());

    String ack = DaemonProtocol.ackFrame("c1", "soft_cancel", "j1", true, null);
    JsonObject ackObj = JsonParser.parseString(ack).getAsJsonObject();
    assertEquals("ack", ackObj.get("type").getAsString());
    assertEquals("soft_cancel", ackObj.get("command").getAsString());
    assertTrue(ackObj.get("accepted").getAsBoolean());

    String pong = DaemonProtocol.pongFrame("p1", true, true, "j1");
    JsonObject pongObj = JsonParser.parseString(pong).getAsJsonObject();
    assertTrue(pongObj.get("busy").getAsBoolean());
    assertTrue(pongObj.get("paused").getAsBoolean());
    assertEquals("j1", pongObj.get("active_job_id").getAsString());
  }
}
