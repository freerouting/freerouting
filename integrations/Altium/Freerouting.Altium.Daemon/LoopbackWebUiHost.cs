using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Freerouting.Altium.Daemon;

/// <summary>
/// Loopback HTTP + WebSocket host serving integrations/shared/web-ui to WebView2 or browser fallback.
/// </summary>
public sealed class LoopbackWebUiHost : IAsyncDisposable
{
    private readonly string _webUiDir;
    private readonly Action<string, JsonObject> _onUiMessage;
    private readonly HttpListener _listener = new();
    private readonly ConcurrentDictionary<Guid, WebSocket> _clients = new();
    private readonly CancellationTokenSource _cts = new();
    private Task? _acceptLoop;

    public string Token { get; } = Convert.ToHexString(RandomNumberGenerator.GetBytes(24)).ToLowerInvariant();
    public int Port { get; private set; }
    public string Url => $"http://127.0.0.1:{Port}/?token={Token}";

    public LoopbackWebUiHost(string webUiDir, Action<string, JsonObject> onUiMessage)
    {
        _webUiDir = Path.GetFullPath(webUiDir);
        _onUiMessage = onUiMessage;
    }

    public string Start()
    {
        Port = FindFreeLoopbackPort();
        _listener.Prefixes.Add($"http://127.0.0.1:{Port}/");
        _listener.Start();
        _acceptLoop = Task.Run(() => AcceptLoopAsync(_cts.Token), _cts.Token);
        return Url;
    }

    public async Task BroadcastAsync(string type, JsonObject payload)
    {
        var frame = new JsonObject { ["type"] = type, ["payload"] = payload }.ToJsonString();
        var bytes = Encoding.UTF8.GetBytes(frame);
        foreach (var (id, ws) in _clients)
        {
            if (ws.State != WebSocketState.Open)
            {
                _clients.TryRemove(id, out _);
                continue;
            }
            try
            {
                await ws.SendAsync(bytes, WebSocketMessageType.Text, true, _cts.Token).ConfigureAwait(false);
            }
            catch
            {
                _clients.TryRemove(id, out _);
            }
        }
    }

    private async Task AcceptLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && _listener.IsListening)
        {
            HttpListenerContext ctx;
            try
            {
                ctx = await _listener.GetContextAsync().ConfigureAwait(false);
            }
            catch
            {
                break;
            }
            _ = Task.Run(() => HandleContextAsync(ctx, ct), ct);
        }
    }

    private async Task HandleContextAsync(HttpListenerContext ctx, CancellationToken ct)
    {
        var req = ctx.Request;
        var res = ctx.Response;
        var expectedHost = $"127.0.0.1:{Port}";
        var reqHost = req.Headers["Host"]?.Trim().ToLowerInvariant();
        if (reqHost != expectedHost && reqHost != $"localhost:{Port}")
        {
            res.StatusCode = 403;
            res.Close();
            return;
        }

        var path = req.Url?.AbsolutePath ?? "/";
        var queryToken = req.QueryString["token"] ?? string.Empty;
        var refererToken = ExtractRefererToken(req.Headers["Refer" + "er"]);
        var cookieToken = req.Cookies["fr_token"]?.Value ?? string.Empty;
        var hasValidQueryToken = CryptographicOperations.FixedTimeEquals(
            Encoding.UTF8.GetBytes(queryToken),
            Encoding.UTF8.GetBytes(Token));
        var isAuthorized = hasValidQueryToken
            || CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(cookieToken),
                Encoding.UTF8.GetBytes(Token))
            || CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(refererToken),
                Encoding.UTF8.GetBytes(Token));

        if (path == "/ws" && req.IsWebSocketRequest)
        {
            var origin = req.Headers["Origin"];
            if (!string.IsNullOrEmpty(origin))
            {
                if (!Uri.TryCreate(origin, UriKind.Absolute, out var originUri)
                    || originUri.Port != Port
                    || (originUri.Host != "127.0.0.1" && originUri.Host != "localhost"))
                {
                    res.StatusCode = 403;
                    res.Close();
                    return;
                }
            }
            if (!CryptographicOperations.FixedTimeEquals(
                    Encoding.UTF8.GetBytes(queryToken),
                    Encoding.UTF8.GetBytes(Token)))
            {
                res.StatusCode = 401;
                res.Close();
                return;
            }
            var wsCtx = await ctx.AcceptWebSocketAsync(null).ConfigureAwait(false);
            await HandleWebSocketAsync(wsCtx.WebSocket, ct).ConfigureAwait(false);
            return;
        }

        if (path == "/focus")
        {
            if (!isAuthorized)
            {
                res.StatusCode = 401;
                res.Close();
                return;
            }
            var uiMode = req.QueryString["ui_mode"] ?? "app_window";
            if (!FocusExistingAppWindow("Freerouting — Altium Designer"))
            {
                LaunchUiUrl(Url, uiMode);
            }
            var focusBytes = Encoding.UTF8.GetBytes("{\"focused\":true}");
            res.ContentType = "application/json; charset=utf-8";
            res.ContentLength64 = focusBytes.Length;
            await res.OutputStream.WriteAsync(focusBytes, ct).ConfigureAwait(false);
            res.Close();
            return;
        }

        string rel;
        if (path == "/favicon.ico")
        {
            rel = Path.Combine("assets", "favicon.ico");
        }
        else
        {
            if (!isAuthorized)
            {
                res.StatusCode = 401;
                res.Close();
                return;
            }
            rel = path.TrimStart('/');
            if (string.IsNullOrEmpty(rel))
            {
                rel = "index.html";
            }
        }
        var uiRoot = Path.GetFullPath(_webUiDir);
        var target = Path.GetFullPath(Path.Combine(uiRoot, rel));
        var relFromRoot = Path.GetRelativePath(uiRoot, target);
        if (relFromRoot.StartsWith("..", StringComparison.Ordinal)
            || Path.IsPathRooted(relFromRoot)
            || !File.Exists(target))
        {
            res.StatusCode = 404;
            res.Close();
            return;
        }

        var bytes = await File.ReadAllBytesAsync(target, ct).ConfigureAwait(false);
        res.ContentType = GetContentType(target);
        res.ContentLength64 = bytes.Length;
        if (hasValidQueryToken)
        {
            res.Headers.Add("Set-Cookie", $"fr_token={Token}; Path=/; HttpOnly; SameSite=Strict");
        }
        await res.OutputStream.WriteAsync(bytes, ct).ConfigureAwait(false);
        res.Close();
    }

    private async Task HandleWebSocketAsync(WebSocket ws, CancellationToken ct)
    {
        var id = Guid.NewGuid();
        _clients[id] = ws;
        var buffer = new byte[64 * 1024];
        try
        {
            while (ws.State == WebSocketState.Open && !ct.IsCancellationRequested)
            {
                using var ms = new MemoryStream();
                WebSocketReceiveResult result;
                do
                {
                    result = await ws.ReceiveAsync(buffer, ct).ConfigureAwait(false);
                    if (result.MessageType == WebSocketMessageType.Close)
                    {
                        await ws.CloseAsync(WebSocketCloseStatus.NormalClosure, "", ct).ConfigureAwait(false);
                        return;
                    }
                    ms.Write(buffer, 0, result.Count);
                } while (!result.EndOfMessage);

                var text = Encoding.UTF8.GetString(ms.ToArray());
                if (JsonNode.Parse(text) is JsonObject msg)
                {
                    var msgType = msg["type"]?.GetValue<string>();
                    var payload = msg["payload"] as JsonObject ?? new JsonObject();
                    if (!string.IsNullOrEmpty(msgType))
                    {
                        _onUiMessage(msgType, payload);
                    }
                }
            }
        }
        catch
        {
        }
        finally
        {
            _clients.TryRemove(id, out _);
            ws.Dispose();
        }
    }

    private static string ExtractRefererToken(string? referrerUrl)
    {
        if (string.IsNullOrWhiteSpace(referrerUrl) || !Uri.TryCreate(referrerUrl, UriKind.Absolute, out var uri))
        {
            return string.Empty;
        }
        var q = uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries);
        foreach (var pair in q)
        {
            var idx = pair.IndexOf('=');
            if (idx > 0 && pair[..idx] == "token")
            {
                return Uri.UnescapeDataString(pair[(idx + 1)..]);
            }
        }
        return string.Empty;
    }

    private static string GetContentType(string filePath) => Path.GetExtension(filePath).ToLowerInvariant() switch
    {
        ".html" => "text/html; charset=utf-8",
        ".js" or ".mjs" => "application/javascript; charset=utf-8",
        ".css" => "text/css; charset=utf-8",
        ".png" => "image/png",
        ".ico" => "image/x-icon",
        ".svg" => "image/svg+xml",
        ".json" => "application/json; charset=utf-8",
        _ => "application/octet-stream",
    };

    public static string? FindChromiumAppBinary()
    {
        if (!OperatingSystem.IsWindows())
        {
            return null;
        }
        var programFiles = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
        var programFilesX86 = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86);
        var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var candidates = new[]
        {
            Path.Combine(programFilesX86, "Microsoft", "Edge", "Application", "msedge.exe"),
            Path.Combine(programFiles, "Microsoft", "Edge", "Application", "msedge.exe"),
            Path.Combine(programFiles, "Google", "Chrome", "Application", "chrome.exe"),
            Path.Combine(programFilesX86, "Google", "Chrome", "Application", "chrome.exe"),
            Path.Combine(localAppData, "Google", "Chrome", "Application", "chrome.exe"),
        };
        return candidates.FirstOrDefault(File.Exists);
    }

    public static string LaunchUiUrl(string url, string uiMode = "app_window")
    {
        var mode = (uiMode ?? "app_window").Trim().ToLowerInvariant().Replace("-", "_");
        if (mode is "auto" or "app_window")
        {
            var browser = FindChromiumAppBinary();
            if (!string.IsNullOrEmpty(browser))
            {
                Process.Start(new ProcessStartInfo
                {
                    FileName = browser,
                    Arguments = $"--app=\"{url}\" --window-size=925,970",
                    UseShellExecute = false,
                    CreateNoWindow = true,
                });
                return "app_window";
            }
        }
        Process.Start(new ProcessStartInfo { FileName = url, UseShellExecute = true });
        return "browser";
    }

    public static bool FocusExistingAppWindow(string titlePrefix = "Freerouting")
    {
        if (!OperatingSystem.IsWindows())
        {
            return false;
        }
        try
        {
            IntPtr matched = IntPtr.Zero;
            EnumWindows((hwnd, _) =>
            {
                if (!IsWindowVisible(hwnd))
                {
                    return true;
                }
                int len = GetWindowTextLengthW(hwnd);
                if (len <= 0)
                {
                    return true;
                }
                var sb = new StringBuilder(len + 1);
                _ = GetWindowTextW(hwnd, sb, sb.Capacity);
                if (sb.ToString().StartsWith(titlePrefix, StringComparison.Ordinal))
                {
                    matched = hwnd;
                    return false;
                }
                return true;
            }, IntPtr.Zero);

            if (matched != IntPtr.Zero)
            {
                ShowWindow(matched, 9); // SW_RESTORE
                SetForegroundWindow(matched);
                return true;
            }
        }
        catch
        {
            // Window focus via Win32 is best-effort; caller falls back to launching a window.
        }
        return false;
    }

    private delegate bool EnumWindowsProc(IntPtr hwnd, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern bool IsWindowVisible(IntPtr hwnd);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetWindowTextLengthW(IntPtr hwnd);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetWindowTextW(IntPtr hwnd, StringBuilder lpString, int nMaxCount);

    [DllImport("user32.dll")]
    private static extern bool ShowWindow(IntPtr hwnd, int nCmdShow);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hwnd);

    private static int FindFreeLoopbackPort()
    {
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        return ((IPEndPoint)listener.LocalEndpoint).Port;
    }

    public async ValueTask DisposeAsync()
    {
        _cts.Cancel();
        foreach (var ws in _clients.Values)
        {
            try { ws.Dispose(); } catch { }
        }
        _clients.Clear();
        _listener.Close();
        if (_acceptLoop is not null)
        {
            try { await _acceptLoop.ConfigureAwait(false); } catch { }
        }
        _cts.Dispose();
    }
}
