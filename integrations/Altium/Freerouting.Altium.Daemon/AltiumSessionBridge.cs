using System.Text.Json.Nodes;

namespace Freerouting.Altium.Daemon;

/// <summary>
/// Geometry adapter contract implemented by PR #1207's PcbDocExtractor / PcbDocBackAnnotator.
/// </summary>
public interface IAltiumBoardBridge
{
    string HostVersion { get; }
    JsonObject GetBoardContext();
    (string DesignName, string DsnContent) ExtractBoardDsn();
    void ApplyRoutedSes(string sesContent);
}

/// <summary>
/// Coordinates NamedPipeDaemonClient, LoopbackWebUiHost, and IAltiumBoardBridge.
/// </summary>
public sealed class AltiumSessionBridge : IAsyncDisposable
{
    private readonly IAltiumBoardBridge _boardBridge;
    private readonly NamedPipeDaemonClient _daemon;
    private readonly LoopbackWebUiHost _webUiHost;
    private string? _activeJobId;
    private string? _pendingSes;
    private string _state = "idle";

    public string WebUiUrl => _webUiHost.Url;

    public AltiumSessionBridge(
        IAltiumBoardBridge boardBridge,
        NamedPipeDaemonClient daemon,
        string webUiDir)
    {
        _boardBridge = boardBridge;
        _daemon = daemon;
        _webUiHost = new LoopbackWebUiHost(webUiDir, OnUiMessage);

        _daemon.OnProgress += msg => _ = _webUiHost.BroadcastAsync("host.progress", msg);
        _daemon.OnUpdateAvailable += msg => _ = _webUiHost.BroadcastAsync("host.update_available", msg);
        _daemon.OnLog += line => _ = _webUiHost.BroadcastAsync("host.log", new JsonObject
        {
            ["level"] = "INFO",
            ["message"] = line,
        });
    }

    public async Task<string> StartAsync(CancellationToken ct = default)
    {
        await _daemon.StartAsync(ct).ConfigureAwait(false);
        return _webUiHost.Start();
    }

    private void OnUiMessage(string msgType, JsonObject payload)
    {
        _ = HandleUiMessageAsync(msgType, payload);
    }

    private async Task HandleUiMessageAsync(string msgType, JsonObject payload)
    {
        switch (msgType)
        {
            case "ui.ready":
            {
                var schemaResp = await _daemon.GetSchemaAsync().ConfigureAwait(false);
                var initPayload = new JsonObject
                {
                    ["protocol_version"] = 1,
                    ["host_eda"] = "Altium Designer",
                    ["host_version"] = _boardBridge.HostVersion,
                    ["freerouting_version"] = schemaResp["freerouting_version"]?.DeepClone(),
                    ["theme"] = "dark",
                    ["state"] = _state,
                    ["board"] = _boardBridge.GetBoardContext(),
                    ["router_settings_schema"] = schemaResp["router_settings_schema"]?.DeepClone(),
                    ["router_settings_defaults"] = schemaResp["router_settings_defaults"]?.DeepClone(),
                    ["saved_settings"] = new JsonObject(),
                };
                await _webUiHost.BroadcastAsync("host.init", initPayload).ConfigureAwait(false);
                break;
            }
            case "route.start":
            {
                await SetStateAsync("extracting", "Extracting Altium PCB...").ConfigureAwait(false);
                var (designName, dsnContent) = _boardBridge.ExtractBoardDsn();
                _activeJobId = $"altium-{Guid.NewGuid():N}"[..16];
                _pendingSes = null;

                var routeReq = new JsonObject
                {
                    ["design"] = new JsonObject { ["name"] = designName, ["content_utf8"] = dsnContent },
                    ["settings"] = payload["settings"]?.DeepClone() ?? new JsonObject(),
                    ["options"] = new JsonObject
                    {
                        ["output_format"] = "ses",
                        ["emit_progress"] = true,
                        ["emit_checkpoints"] = false,
                        ["run_drc"] = true,
                    },
                };

                await SetStateAsync("routing", "Routing in progress...").ConfigureAwait(false);
                var result = await _daemon.RouteAsync(routeReq, _activeJobId).ConfigureAwait(false);
                _activeJobId = null;
                var sesOut = result["outputs"]?["ses"]?["content_utf8"]?.GetValue<string>();
                if (!string.IsNullOrEmpty(sesOut))
                {
                    await SetStateAsync("applying", "Back-annotating Altium PCB...").ConfigureAwait(false);
                    _boardBridge.ApplyRoutedSes(sesOut);
                    _pendingSes = sesOut;
                }

                await _webUiHost.BroadcastAsync("host.completed", new JsonObject
                {
                    ["status"] = result["status"]?.DeepClone(),
                    ["completed"] = result["completed"]?.DeepClone(),
                    ["drc_clean"] = result["drc_clean"]?.DeepClone(),
                    ["unrouted_connections"] = result["unrouted_connections"]?.DeepClone(),
                    ["clearance_violation_count"] = result["clearance_violation_count"]?.DeepClone(),
                    ["vias"] = result["vias"]?.DeepClone(),
                    ["trace_length_mm"] = result["trace_length_mm"]?.DeepClone(),
                    ["execution_time_ms"] = result["execution_time_ms"]?.DeepClone(),
                    ["auto_applied"] = !string.IsNullOrEmpty(sesOut),
                }).ConfigureAwait(false);

                await SetStateAsync("idle", "Routing complete and applied to board.")
                    .ConfigureAwait(false);
                break;
            }
            case "route.pause" when _activeJobId is not null:
                await _daemon.PauseAsync(_activeJobId).ConfigureAwait(false);
                await SetStateAsync("paused", "Routing paused.").ConfigureAwait(false);
                break;
            case "route.resume" when _activeJobId is not null:
                await _daemon.ResumeAsync(_activeJobId).ConfigureAwait(false);
                await SetStateAsync("routing", "Routing resumed...").ConfigureAwait(false);
                break;
            case "route.stop_keep_best" when _activeJobId is not null:
                await SetStateAsync("stopping", "Stopping with best checkpoint...").ConfigureAwait(false);
                await _daemon.SoftCancelAsync(_activeJobId).ConfigureAwait(false);
                break;
            case "route.abort" when _activeJobId is not null:
                await _daemon.HardCancelAsync(_activeJobId).ConfigureAwait(false);
                _pendingSes = null;
                await SetStateAsync("idle", "Routing aborted.").ConfigureAwait(false);
                break;
            case "route.apply" when _pendingSes is not null:
                await SetStateAsync("applying", "Back-annotating Altium PCB...").ConfigureAwait(false);
                _boardBridge.ApplyRoutedSes(_pendingSes);
                _pendingSes = null;
                await SetStateAsync("idle", "Applied routed board.").ConfigureAwait(false);
                break;
            case "route.discard":
                _pendingSes = null;
                await SetStateAsync("idle", "Discarded pending routing.").ConfigureAwait(false);
                break;
        }
    }

    private Task SetStateAsync(string state, string message)
    {
        _state = state;
        return _webUiHost.BroadcastAsync("host.state", new JsonObject
        {
            ["state"] = state,
            ["message"] = message,
            ["can_apply"] = _pendingSes is not null,
            ["can_discard"] = _pendingSes is not null,
        });
    }

    public async ValueTask DisposeAsync()
    {
        await _webUiHost.DisposeAsync().ConfigureAwait(false);
        await _daemon.DisposeAsync().ConfigureAwait(false);
    }
}
