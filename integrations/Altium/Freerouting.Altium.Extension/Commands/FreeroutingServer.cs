#nullable enable
using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using DXP;
using Freerouting.Altium.Daemon;
using PCB;
using RT_ClientServerInterface;
using RT_PCB;

namespace CSharpPlugin
{
    /// <summary>
    /// Altium Designer DXP plugin factory entry point invoked by X2.exe.
    /// </summary>
    public sealed class PluginFactory
    {
        public object InvokePluginFactory(IClient client)
        {
            Freerouting.Altium.Extension.Commands.FreeroutingServerModule.LogTrace(
                "InvokePluginFactory called by Altium DXP host.");
            try
            {
                return new Freerouting.Altium.Extension.Commands.FreeroutingServerModule(client);
            }
            catch (Exception ex)
            {
                Freerouting.Altium.Extension.Commands.FreeroutingServerModule.LogError(
                    "InvokePluginFactory failed while constructing FreeroutingServerModule", ex);
                throw;
            }
        }
    }
}

namespace Freerouting.Altium.Extension.Commands
{
    /// <summary>
    /// DXP ServerModule registering the single Freerouting Web UI launcher command.
    /// </summary>
    public sealed class FreeroutingServerModule : ServerModule, IDisposable
    {
        private const long MaxLogFileBytes = 5L * 1024 * 1024;
        private static readonly object LogLock = new();
        private static readonly string LogDirectory = ResolveLogDirectory();
        private static readonly string TraceLogPath =
            Path.Combine(LogDirectory, "freerouting_altium_trace.log");
        private static readonly string ErrorLogPath =
            Path.Combine(LogDirectory, "freerouting_altium_error.log");
        private static readonly string? IconPath = ResolveIconPath();

        private static string ResolveLogDirectory()
        {
            var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            var baseDir = !string.IsNullOrWhiteSpace(localAppData)
                ? Path.Combine(localAppData, "freerouting", "logs", "altium")
                : Path.Combine(Path.GetTempPath(), "freerouting", "logs", "altium");
            return baseDir;
        }

        private static string? ResolveIconPath()
        {
            try
            {
                var assemblyDir = Path.GetDirectoryName(typeof(FreeroutingServerModule).Assembly.Location);
                if (!string.IsNullOrEmpty(assemblyDir))
                {
                    var candidate = Path.Combine(assemblyDir, "Freerouting.png");
                    if (File.Exists(candidate)) return candidate;
                }
            }
            catch
            {
                // Best-effort icon lookup.
            }
            return null;
        }

        private static void AppendLogLine(string path, string content)
        {
            lock (LogLock)
            {
                Directory.CreateDirectory(LogDirectory);
                if (File.Exists(path) && new FileInfo(path).Length >= MaxLogFileBytes)
                {
                    var backup = path + ".old";
                    if (File.Exists(backup)) File.Delete(backup);
                    File.Move(path, backup);
                }
                File.AppendAllText(path, content);
            }
        }

        public static IClient? HostClient { get; private set; }

        private readonly Lazy<FreeroutingServer> _server = new(() => new FreeroutingServer());

        public FreeroutingServerModule(IClient client) : base("Freerouting")
        {
            HostClient = client;
            LogTrace("FreeroutingServerModule instantiated.");
        }

        public static void LogTrace(string message)
        {
            Trace.WriteLine($"[Freerouting.Altium] {message}");
            try
            {
                AppendLogLine(
                    TraceLogPath,
                    $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}] {message}{Environment.NewLine}");
            }
            catch
            {
                // Best-effort file trace logging.
            }
        }

        public static void LogError(string message, Exception? ex = null)
        {
            Trace.TraceError($"[Freerouting.Altium] {message}" + (ex != null ? $": {ex}" : ""));
            try
            {
                AppendLogLine(
                    ErrorLogPath,
                    $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}] {message}{Environment.NewLine}{ex}{Environment.NewLine}");
            }
            catch
            {
                // Best-effort file error logging.
            }
        }

        protected override IServerDocument? NewDocumentInstance(string kind, string fileName) => null;

        protected override void InitializeCommands()
        {
            base.InitializeCommands();
            if (CommandLauncher is CommandLauncher launcher)
            {
                launcher.RegisterCommand("AutoRoute", Command_AutoRoute, GetCommandState_Default);
                LogTrace("Registered Freerouting AutoRoute command.");
            }
            else
            {
                LogError("InitializeCommands: CommandLauncher is null.");
            }
        }

        private void GetCommandState_Default(
            IServerDocumentView argContext,
            StringBuilder argParameters,
            ref bool enabled,
            ref bool isChecked,
            ref bool visible,
            StringBuilder caption,
            StringBuilder imageFile)
        {
            enabled = true;
            visible = true;
            isChecked = false;
            if (imageFile != null && !string.IsNullOrEmpty(IconPath) && IconPath.Length <= imageFile.MaxCapacity)
            {
                imageFile.Clear();
                imageFile.Append(IconPath);
            }
        }

        private void Command_AutoRoute(IServerDocumentView argContext, StringBuilder argParameters)
        {
            try
            {
                IPCB_ServerInterface? pcbServer = GlobalVars.PCBServer;
                IPCB_Board? board = pcbServer?.GetCurrentPCBBoard();
                if (pcbServer == null || board == null)
                {
                    LogError("Command_AutoRoute invoked with no active PCB document.");
                    return;
                }
                var uiSyncContext = SynchronizationContext.Current;
                if (uiSyncContext == null)
                {
                    LogError("Command_AutoRoute captured a null SynchronizationContext; STA marshaling will fall back to the caller thread.");
                }
                _ = Task.Run(async () =>
                {
                    try
                    {
                        await _server.Value.LaunchAsync(pcbServer, board, uiSyncContext: uiSyncContext).ConfigureAwait(false);
                    }
                    catch (Exception ex)
                    {
                        LogError("Failed to launch Freerouting Web UI", ex);
                    }
                });
            }
            catch (Exception ex)
            {
                LogError("Unhandled error in Command_AutoRoute", ex);
            }
        }

        public void Dispose()
        {
            if (_server.IsValueCreated)
            {
                _server.Value.Dispose();
            }
        }
    }

    /// <summary>
    /// Coordinates AltiumBoardBridge, NamedPipeDaemonClient, and AltiumSessionBridge.
    /// </summary>
    public sealed class FreeroutingServer : IDisposable
    {
        private AltiumSessionBridge? _activeBridge;

        public async Task LaunchAsync(
            IPCB_ServerInterface pcbServer,
            IPCB_Board board,
            string hostVersion = "AD",
            SynchronizationContext? uiSyncContext = null)
        {
            if (pcbServer == null) throw new ArgumentNullException(nameof(pcbServer));
            if (board == null) throw new ArgumentNullException(nameof(board));

            if (_activeBridge != null)
            {
                _activeBridge.LaunchOrFocusCompanionUi();
                return;
            }

            var extensionDir = Path.GetDirectoryName(typeof(FreeroutingServer).Assembly.Location)
                ?? AppContext.BaseDirectory;
            var cliPath = NamedPipeDaemonClient.ResolveCliBinary(extensionDir);
            var webUiDir = ResolveWebUiDir(extensionDir);
            var checkUpdates = !string.Equals(
                Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__CHECK_FOR_UPDATES"),
                "false",
                StringComparison.OrdinalIgnoreCase);

            var daemon = new NamedPipeDaemonClient(cliPath, checkForUpdates: checkUpdates);
            var bridge = new AltiumSessionBridge(
                new AltiumBoardBridge(pcbServer, board, hostVersion, uiSyncContext),
                daemon,
                webUiDir,
                FreeroutingServerModule.LogError);
            await bridge.StartAsync().ConfigureAwait(false);
            _activeBridge = bridge;
            bridge.LaunchOrFocusCompanionUi();
        }

        private static string ResolveWebUiDir(string extensionDir)
        {
            var packaged = Path.Combine(extensionDir, "_shared", "web-ui");
            if (Directory.Exists(packaged)) return packaged;

            var dir = new DirectoryInfo(extensionDir);
            while (dir != null)
            {
                var candidate = Path.Combine(dir.FullName, "integrations", "shared", "web-ui");
                if (Directory.Exists(candidate)) return candidate;
                dir = dir.Parent;
            }
            throw new DirectoryNotFoundException("Could not locate shared web-ui directory.");
        }

        public void Dispose()
        {
            if (_activeBridge != null)
            {
                _activeBridge.DisposeAsync().AsTask().GetAwaiter().GetResult();
                _activeBridge = null;
            }
        }
    }
}
