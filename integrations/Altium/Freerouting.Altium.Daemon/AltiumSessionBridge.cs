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
    bool SupportsRollback => false;
    string? RollbackUnavailableReason =>
        "Reload is unavailable in Altium Designer; use Altium Undo (Ctrl+Z) to revert applied routing.";
}

/// <summary>
/// Coordinates NamedPipeDaemonClient, LoopbackWebUiHost, and IAltiumBoardBridge.
/// </summary>
public sealed class AltiumSessionBridge : IAsyncDisposable
{
    private readonly IAltiumBoardBridge _boardBridge;
    private readonly NamedPipeDaemonClient _daemon;
    private readonly LoopbackWebUiHost _webUiHost;
    private readonly Action<string, Exception?>? _errorLogger;
    private readonly List<string> _recentLogs = new();
    private readonly object _logLock = new();
    private JsonObject _sessionSettings = new();
    private string? _freeroutingVersion;
    private string? _activeJobId;
    private string? _pendingSes;
    private string _state = "idle";

    public string WebUiUrl => _webUiHost.Url;

    public AltiumSessionBridge(
        IAltiumBoardBridge boardBridge,
        NamedPipeDaemonClient daemon,
        string webUiDir,
        Action<string, Exception?>? errorLogger = null)
    {
        _boardBridge = boardBridge;
        _daemon = daemon;
        _errorLogger = errorLogger;
        _webUiHost = new LoopbackWebUiHost(webUiDir, OnUiMessage);

        _daemon.OnProgress += msg =>
        {
            _ = _webUiHost.BroadcastAsync("host.progress", msg);
            if (msg["message"] is JsonValue msgValue &&
                msgValue.TryGetValue<string>(out var message) &&
                !string.IsNullOrWhiteSpace(message))
            {
                AppendLog(message);
                _ = _webUiHost.BroadcastAsync("host.log", new JsonObject
                {
                    ["level"] = "INFO",
                    ["message"] = message,
                });
            }
        };
        _daemon.OnUpdateAvailable += msg => _ = _webUiHost.BroadcastAsync("host.update_available", msg);
        _daemon.OnLog += line =>
        {
            AppendLog(line);
            _ = _webUiHost.BroadcastAsync("host.log", new JsonObject
            {
                ["level"] = "INFO",
                ["message"] = line,
            });
        };
    }

    public async Task<string> StartAsync(CancellationToken ct = default)
    {
        var ready = await _daemon.StartAsync(ct).ConfigureAwait(false);
        _freeroutingVersion = ready["freerouting_version"]?.GetValue<string>();
        return _webUiHost.Start();
    }

    public string LaunchOrFocusCompanionUi()
    {
        if (LoopbackWebUiHost.FocusExistingAppWindow("Freerouting — Altium Designer"))
        {
            return "focused";
        }
        var uiMode = Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__UI_MODE") ?? "app_window";
        return LoopbackWebUiHost.LaunchUiUrl(WebUiUrl, uiMode);
    }

    private void OnUiMessage(string msgType, JsonObject payload)
    {
        _ = HandleUiMessageAsync(msgType, payload);
    }

    internal async Task HandleUiMessageAsync(string msgType, JsonObject payload)
    {
        try
        {
            await DispatchUiMessageAsync(msgType, payload).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            if (msgType is "route.start" or "route.apply")
            {
                _activeJobId = null;
            }
            AppendLog($"[ERROR] {msgType}: {ex.Message}");
            try
            {
                _errorLogger?.Invoke($"Operation '{msgType}' failed", ex);
            }
            catch
            {
                // Best-effort external error logging.
            }
            try
            {
                await _webUiHost.BroadcastAsync("host.error", new JsonObject
                {
                    ["code"] = msgType == "route.apply" ? "APPLY_FAILED" : "ROUTE_ERROR",
                    ["message"] = ex.Message,
                }).ConfigureAwait(false);
                await SetStateAsync("error", $"Operation '{msgType}' failed: {ex.Message}").ConfigureAwait(false);
            }
            catch
            {
                _state = "error";
            }
        }
    }

    private async Task DispatchUiMessageAsync(string msgType, JsonObject payload)
    {
        switch (msgType)
        {
            case "ui.ready":
            {
                var schemaResp = await _daemon.GetSchemaAsync().ConfigureAwait(false);
                _freeroutingVersion = schemaResp["freerouting_version"]?.GetValue<string>() ?? _freeroutingVersion;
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
                    ["saved_settings"] = _sessionSettings.DeepClone(),
                    ["plugin_settings"] = ReadPluginSettingsFromEnv(),
                    ["supports_rollback"] = _boardBridge.SupportsRollback,
                    ["rollback_unavailable_reason"] = _boardBridge.RollbackUnavailableReason,
                };
                await _webUiHost.BroadcastAsync("host.init", initPayload).ConfigureAwait(false);
                break;
            }
            case "settings.save":
            case "settings.update":
            {
                if (payload["settings"] is JsonObject updated)
                {
                    _sessionSettings = (JsonObject)updated.DeepClone();
                }
                break;
            }
            case "settings.reset":
            {
                _sessionSettings = new JsonObject();
                break;
            }
            case "diagnostics.export":
            {
                JsonArray logsCopy;
                lock (_logLock)
                {
                    logsCopy = new JsonArray(_recentLogs.Select(l => (JsonNode)JsonValue.Create(l)!).ToArray());
                }
                await _webUiHost.BroadcastAsync("host.diagnostics", new JsonObject
                {
                    ["bundle"] = new JsonObject
                    {
                        ["host_eda"] = "Altium Designer",
                        ["host_version"] = _boardBridge.HostVersion,
                        ["freerouting_version"] = _freeroutingVersion ?? "",
                        ["state"] = _state,
                        ["plugin_settings"] = ReadPluginSettingsFromEnv(),
                        ["saved_settings"] = _sessionSettings.DeepClone(),
                        ["recent_logs"] = logsCopy,
                    },
                }).ConfigureAwait(false);
                break;
            }
            case "route.start":
            {
                await SetStateAsync("extracting", "Extracting Altium PCB...").ConfigureAwait(false);
                var (designName, dsnContent) = _boardBridge.ExtractBoardDsn();
                _activeJobId = $"altium-{Guid.NewGuid():N}"[..16];
                _pendingSes = null;
                if (payload["settings"] is JsonObject startSettings)
                {
                    _sessionSettings = (JsonObject)startSettings.DeepClone();
                }

                var routeReq = new JsonObject
                {
                    ["design"] = new JsonObject { ["name"] = designName, ["content_utf8"] = dsnContent },
                    ["settings"] = _sessionSettings.DeepClone(),
                    ["options"] = new JsonObject
                    {
                        ["output_format"] = "ses",
                        ["emit_progress"] = true,
                        ["emit_checkpoints"] = false,
                        ["run_drc"] = true,
                    },
                };
                if (payload["routing_scope"] is JsonObject scope && scope["mode"]?.GetValue<string>() == "selected")
                {
                    routeReq["routing_scope"] = new JsonObject
                    {
                        ["include_net_names"] = scope["include_net_names"]?.DeepClone() ?? new JsonArray(),
                        ["include_component_refs"] = scope["include_component_refs"]?.DeepClone() ?? new JsonArray(),
                        ["lock_unscoped_traces"] = scope["lock_unscoped_traces"]?.GetValue<bool>() ?? true,
                    };
                }

                await SetStateAsync("routing", "Routing in progress...").ConfigureAwait(false);
                var result = await _daemon.RouteAsync(routeReq, _activeJobId).ConfigureAwait(false);
                _activeJobId = null;
                var sesOut = result["outputs"]?["ses"]?["content_utf8"]?.GetValue<string>();
                if (!string.IsNullOrEmpty(sesOut))
                {
                    await SetStateAsync("applying", "Back-annotating Altium PCB...").ConfigureAwait(false);
                    _boardBridge.ApplyRoutedSes(sesOut);
                    _pendingSes = null;
                }

                await _webUiHost.BroadcastAsync("host.completed", new JsonObject
                {
                    ["status"] = result["status"]?.DeepClone(),
                    ["completed"] = result["completed"]?.DeepClone(),
                    ["drc_clean"] = result["drc_clean"]?.DeepClone(),
                    ["unrouted_connections"] = result["unrouted_connections"]?.DeepClone(),
                    ["clearance_violation_count"] = result["clearance_violation_count"]?.DeepClone(),
                    ["board_score"] = result["board_score"]?.DeepClone() ?? result["router_score"]?.DeepClone(),
                    ["vias"] = result["vias"]?.DeepClone(),
                    ["trace_length_mm"] = result["trace_length_mm"]?.DeepClone(),
                    ["execution_time_ms"] = result["execution_time_ms"]?.DeepClone(),
                    ["auto_applied"] = !string.IsNullOrEmpty(sesOut),
                }).ConfigureAwait(false);

                await SetStateAsync("idle", !string.IsNullOrEmpty(sesOut)
                    ? "Routing complete and applied to Altium PCB."
                    : "Routing complete.")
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
            ["can_discard"] = _boardBridge.SupportsRollback && _pendingSes is not null,
            ["supports_rollback"] = _boardBridge.SupportsRollback,
            ["rollback_unavailable_reason"] = _boardBridge.RollbackUnavailableReason,
        });
    }

    private void AppendLog(string line)
    {
        lock (_logLock)
        {
            _recentLogs.Add(line);
            if (_recentLogs.Count > 200)
            {
                _recentLogs.RemoveAt(0);
            }
        }
    }

    private static JsonObject ReadPluginSettingsFromEnv() => new()
    {
        ["cli_path"] = Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH"),
        ["dev_mode"] = string.Equals(
            Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__DEV_MODE"),
            "true",
            StringComparison.OrdinalIgnoreCase),
        ["ui_mode"] = Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__UI_MODE") ?? "app_window",
        ["check_for_updates"] = !string.Equals(
            Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__CHECK_FOR_UPDATES"),
            "false",
            StringComparison.OrdinalIgnoreCase),
    };

    public async ValueTask DisposeAsync()
    {
        await _webUiHost.DisposeAsync().ConfigureAwait(false);
        await _daemon.DisposeAsync().ConfigureAwait(false);
    }
}
