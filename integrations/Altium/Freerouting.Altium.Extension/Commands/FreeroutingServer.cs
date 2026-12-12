using System;
using System.IO;
using System.Threading.Tasks;
using Freerouting.Altium.Daemon;
using Freerouting.Altium.Extension.Sdk;

namespace Freerouting.Altium.Extension.Commands
{
    /// <summary>
    /// DXP Server entrypoint wiring Altium's Auto-Route command to the Shared Web UI + NamedPipeDaemonClient.
    /// </summary>
    public sealed class FreeroutingServer : IDisposable
    {
        private AltiumSessionBridge? _activeBridge;

        public async Task LaunchAsync(IPCB_Board board, string hostVersion = "AD")
        {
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
            var bridge = new AltiumSessionBridge(new AltiumBoardBridge(board, hostVersion), daemon, webUiDir);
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
