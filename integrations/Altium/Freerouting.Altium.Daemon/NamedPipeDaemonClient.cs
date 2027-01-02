using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Freerouting.Altium.Daemon;

/// <summary>
/// Offline binary resolver and Windows Named Pipe NDJSON client for freerouting-cli.exe.
/// </summary>
public sealed class NamedPipeDaemonClient : IAsyncDisposable
{
    private readonly string _cliPath;
    private readonly bool _checkForUpdates;
    private readonly string _pipeName;
    private Process? _process;
    private NamedPipeClientStream? _pipe;
    private StreamReader? _reader;
    private StreamWriter? _writer;
    private readonly SemaphoreSlim _writeLock = new(1, 1);
    private readonly ConcurrentDictionary<string, TaskCompletionSource<JsonObject>> _pending = new();
    private readonly TaskCompletionSource<JsonObject> _readyTcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private CancellationTokenSource? _cts;
    private Task? _readLoop;

    public event Action<JsonObject>? OnProgress;
    public event Action<JsonObject>? OnCheckpoint;
    public event Action<JsonObject>? OnUpdateAvailable;
    public event Action<string>? OnLog;

    public JsonObject? ReadyInfo { get; private set; }
    public JsonObject? UpdateInfo { get; private set; }

    public NamedPipeDaemonClient(string cliPath, bool checkForUpdates = true, string? pipeName = null)
    {
        _cliPath = cliPath;
        _checkForUpdates = checkForUpdates;
        _pipeName = string.IsNullOrWhiteSpace(pipeName)
            ? $"freerouting-altium-{Guid.NewGuid():N}"[..32]
            : pipeName;
    }

    public static string ResolveCliBinary(string? pluginRoot = null, string? explicitPath = null)
    {
        var envOverride = !string.IsNullOrWhiteSpace(explicitPath)
            ? explicitPath
            : Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH");

        if (!string.IsNullOrWhiteSpace(envOverride) && File.Exists(envOverride))
        {
            return Path.GetFullPath(envOverride);
        }

        if (!string.IsNullOrWhiteSpace(pluginRoot))
        {
            var candidates = new[]
            {
                Path.Combine(pluginRoot, "bin", "windows-x64", "freerouting-cli.exe"),
                Path.Combine(pluginRoot, "bin", "freerouting-cli.exe"),
            };
            foreach (var c in candidates)
            {
                if (File.Exists(c))
                {
                    return Path.GetFullPath(c);
                }
            }
        }

        var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
        foreach (var dir in pathEnv.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            var candidate = Path.Combine(dir.Trim(), "freerouting-cli.exe");
            if (File.Exists(candidate))
            {
                return Path.GetFullPath(candidate);
            }
        }

        throw new FileNotFoundException(
            "Could not locate offline freerouting-cli.exe. Set FREEROUTING__PLUGIN__CLI_PATH or reinstall the Altium extension.");
    }

    public async Task<JsonObject> StartAsync(CancellationToken ct = default)
    {
        var psi = new ProcessStartInfo
        {
            FileName = _cliPath,
            Arguments = $"--cli.daemon=pipe --cli.daemon_pipe={_pipeName} --cli.daemon_parent_pid={Process.GetCurrentProcess().Id}"
                + (_checkForUpdates ? "" : " --plugin.check_for_updates=false"),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardError = true,
        };

        _process = Process.Start(psi) ?? throw new InvalidOperationException("Failed to start freerouting-cli.exe");
        var stderrBuffer = new List<string>();
        var stderrLock = new object();
        var connectCompleted = 0;
        using var exitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        _process.EnableRaisingEvents = true;
        _process.Exited += (_, _) =>
        {
            if (Interlocked.CompareExchange(ref connectCompleted, 1, 0) == 0)
            {
                try
                {
                    exitCts.Cancel();
                }
                catch (ObjectDisposedException)
                {
                    // Connect phase already finished and disposed exitCts.
                }
            }
            string stderrText;
            lock (stderrLock)
            {
                stderrText = string.Join(Environment.NewLine, stderrBuffer);
            }
            var details = string.IsNullOrWhiteSpace(stderrText) ? string.Empty : $"{Environment.NewLine}{stderrText}";
            _readyTcs.TrySetException(new InvalidOperationException(
                $"freerouting-cli.exe exited unexpectedly with code {_process.ExitCode}.{details}"));
        };
        _process.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrEmpty(e.Data))
            {
                lock (stderrLock)
                {
                    if (stderrBuffer.Count < 50)
                    {
                        stderrBuffer.Add(e.Data);
                    }
                }
                OnLog?.Invoke(e.Data);
            }
        };
        _process.BeginErrorReadLine();

        // Bidirectional pipe direction (3 = read/write)
        _pipe = new NamedPipeClientStream(".", _pipeName, (PipeDirection)3, PipeOptions.Asynchronous);
        try
        {
            await _pipe.ConnectAsync(15000, exitCts.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested && _process.HasExited)
        {
            string stderrText;
            lock (stderrLock)
            {
                stderrText = string.Join(Environment.NewLine, stderrBuffer);
            }
            var details = string.IsNullOrWhiteSpace(stderrText) ? string.Empty : $"{Environment.NewLine}{stderrText}";
            throw new InvalidOperationException(
                $"freerouting-cli.exe exited before connecting pipe (exit code {_process.ExitCode}).{details}");
        }
        finally
        {
            Interlocked.Exchange(ref connectCompleted, 1);
        }
        _reader = new StreamReader(_pipe, Encoding.UTF8, detectEncodingFromByteOrderMarks: false, leaveOpen: true);
        _writer = new StreamWriter(_pipe, new UTF8Encoding(false), leaveOpen: true) { AutoFlush = true };

        _cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        _readLoop = Task.Run(() => ReadLoopAsync(_cts.Token), _cts.Token);

        ReadyInfo = await _readyTcs.Task.WaitAsync(TimeSpan.FromSeconds(15), ct).ConfigureAwait(false);
        return ReadyInfo;
    }

    public Task<JsonObject> PingAsync(CancellationToken ct = default) =>
        RequestAsync("ping", new JsonObject(), ct: ct);

    public Task<JsonObject> GetSchemaAsync(CancellationToken ct = default) =>
        RequestAsync("get_schema", new JsonObject(), ct: ct);

    public Task<JsonObject> PauseAsync(string targetId, CancellationToken ct = default) =>
        RequestAsync("pause", new JsonObject { ["target_id"] = targetId }, ct: ct);

    public Task<JsonObject> ResumeAsync(string targetId, CancellationToken ct = default) =>
        RequestAsync("resume", new JsonObject { ["target_id"] = targetId }, ct: ct);

    public Task<JsonObject> SoftCancelAsync(string targetId, CancellationToken ct = default) =>
        RequestAsync("soft_cancel", new JsonObject { ["target_id"] = targetId }, ct: ct);

    public Task<JsonObject> HardCancelAsync(string targetId, CancellationToken ct = default) =>
        RequestAsync("hard_cancel", new JsonObject { ["target_id"] = targetId }, ct: ct);

    public Task<JsonObject> RouteAsync(JsonObject routePayload, string? jobId = null, CancellationToken ct = default) =>
        RequestAsync("route", routePayload, jobId, ct);

    public async Task<JsonObject> RequestAsync(
        string type,
        JsonObject payload,
        string? requestId = null,
        CancellationToken ct = default)
    {
        if (_writer is null)
        {
            throw new InvalidOperationException("Daemon client is not connected.");
        }

        var id = requestId ?? $"{type}-{Guid.NewGuid():N}"[..16];
        payload["type"] = type;
        payload["id"] = id;

        var tcs = new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        _pending[id] = tcs;
        try
        {
            var line = payload.ToJsonString();
            await _writeLock.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                await _writer.WriteLineAsync(line.AsMemory(), ct).ConfigureAwait(false);
            }
            finally
            {
                _writeLock.Release();
            }
            return await tcs.Task.WaitAsync(ct).ConfigureAwait(false);
        }
        finally
        {
            _pending.TryRemove(id, out _);
        }
    }

    private async Task ReadLoopAsync(CancellationToken ct)
    {
        if (_reader is null)
        {
            return;
        }
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var line = await _reader.ReadLineAsync(ct).ConfigureAwait(false);
                if (line is null)
                {
                    break;
                }
                if (string.IsNullOrWhiteSpace(line))
                {
                    continue;
                }
                if (JsonNode.Parse(line) is not JsonObject obj)
                {
                    continue;
                }
                Dispatch(obj);
            }
        }
        catch (OperationCanceledException)
        {
        }
        catch (Exception ex)
        {
            _readyTcs.TrySetException(ex);
            foreach (var kv in _pending)
            {
                kv.Value.TrySetException(ex);
            }
        }
    }

    private void Dispatch(JsonObject obj)
    {
        var type = obj["type"]?.GetValue<string>();
        var id = obj["id"]?.GetValue<string>();

        switch (type)
        {
            case "ready":
                _readyTcs.TrySetResult(obj);
                return;
            case "update_available":
                UpdateInfo = obj;
                OnUpdateAvailable?.Invoke(obj);
                return;
            case "progress":
                OnProgress?.Invoke(obj);
                return;
            case "log":
                if (obj["message"] is JsonValue logValue &&
                    logValue.TryGetValue<string>(out var logMsg) &&
                    !string.IsNullOrWhiteSpace(logMsg))
                {
                    OnLog?.Invoke(logMsg);
                }
                return;
            case "checkpoint":
                OnCheckpoint?.Invoke(obj);
                return;
        }

        if (id is not null && _pending.TryGetValue(id, out var tcs))
        {
            if (type == "error")
            {
                var code = obj["code"]?.GetValue<string>() ?? "DAEMON_ERROR";
                var msg = obj["message"]?.GetValue<string>() ?? "Unknown daemon error";
                tcs.TrySetException(new InvalidOperationException($"{code}: {msg}"));
            }
            else
            {
                tcs.TrySetResult(obj);
            }
        }
    }

    public async ValueTask DisposeAsync()
    {
        if (_writer is not null && _process is { HasExited: false })
        {
            try
            {
                using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(3));
                await RequestAsync("shutdown", new JsonObject { ["cancel_mode"] = "hard" }, ct: cts.Token)
                    .ConfigureAwait(false);
            }
            catch
            {
            }
        }

        _cts?.Cancel();
        if (_readLoop is not null)
        {
            try { await _readLoop.ConfigureAwait(false); } catch { }
        }
        _reader?.Dispose();
        _writer?.Dispose();
        if (_pipe is not null)
        {
            await _pipe.DisposeAsync().ConfigureAwait(false);
        }
        if (_process is { HasExited: false })
        {
            try { _process.Kill(entireProcessTree: true); } catch { }
        }
        _process?.Dispose();
        _writeLock.Dispose();
    }
}
