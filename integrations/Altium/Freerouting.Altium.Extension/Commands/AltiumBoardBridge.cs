#nullable enable
using System;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using System.Threading;
using Freerouting.Altium.Core.Dsn;
using Freerouting.Altium.Core.Ses;
using Freerouting.Altium.Daemon;
using Freerouting.Altium.Extension.BackAnnotation;
using Freerouting.Altium.Extension.Extraction;
using RT_PCB;

namespace Freerouting.Altium.Extension.Commands
{
    /// <summary>
    /// Adapts Altium's IPCB_Board (via PcbDocExtractor &amp; PcbDocBackAnnotator) to IAltiumBoardBridge.
    /// </summary>
    public sealed class AltiumBoardBridge : IAltiumBoardBridge
    {
        private readonly IPCB_ServerInterface _pcbServer;
        private readonly IPCB_Board _board;
        private readonly SynchronizationContext? _uiSyncContext;
        private readonly PcbDocExtractor _extractor = new PcbDocExtractor();
        private readonly PcbDocBackAnnotator _backAnnotator = new PcbDocBackAnnotator();

        public string HostVersion { get; }

        public AltiumBoardBridge(
            IPCB_ServerInterface pcbServer,
            IPCB_Board board,
            string hostVersion = "AD",
            SynchronizationContext? uiSyncContext = null)
        {
            _pcbServer = pcbServer ?? throw new ArgumentNullException(nameof(pcbServer));
            _board = board ?? throw new ArgumentNullException(nameof(board));
            _uiSyncContext = uiSyncContext;
            HostVersion = hostVersion;
        }

        private T RunOnUiThread<T>(Func<T> action)
        {
            if (_uiSyncContext == null || ReferenceEquals(SynchronizationContext.Current, _uiSyncContext))
            {
                return action();
            }
            T result = default!;
            Exception? captured = null;
            _uiSyncContext.Send(_ =>
            {
                try
                {
                    result = action();
                }
                catch (Exception ex)
                {
                    captured = ex;
                }
            }, null);
            if (captured != null)
            {
                throw captured;
            }
            return result;
        }

        private void RunOnUiThread(Action action)
        {
            RunOnUiThread(() =>
            {
                action();
                return true;
            });
        }

        private IPCB_Board ResolveActiveBoard()
        {
            return _pcbServer.GetCurrentPCBBoard() ?? _board;
        }

        public JsonObject GetBoardContext()
        {
            return RunOnUiThread(() =>
            {
                var model = _extractor.Extract(ResolveActiveBoard());
                var layers = new JsonArray(model.Layers.Select(l => (JsonNode)new JsonObject
                {
                    ["name"] = l.Name,
                    ["type"] = l.Type.ToString().ToLowerInvariant(),
                }).ToArray());
                var nets = new JsonArray(model.Nets.Select(n => (JsonNode)JsonValue.Create(n.Name)!).ToArray());
                var components = new JsonArray(model.Components.Select(p => (JsonNode)JsonValue.Create(p.Designator)!).ToArray());
                return new JsonObject
                {
                    ["name"] = model.Name,
                    ["layers"] = layers,
                    ["nets"] = nets,
                    ["components"] = components,
                    ["selected_nets"] = new JsonArray(),
                    ["selected_components"] = new JsonArray(),
                };
            });
        }

        public (string DesignName, string DsnContent) ExtractBoardDsn()
        {
            return RunOnUiThread(() =>
            {
                var model = _extractor.Extract(ResolveActiveBoard());
                using var sw = new StringWriter();
                new DsnStreamWriter().Write(model, sw);
                var dsn = sw.ToString();
                try
                {
                    File.WriteAllText(Path.Combine(Path.GetTempPath(), "freerouting_last_extracted.dsn"), dsn);
                }
                catch { }
                return ($"{model.Name}.dsn", dsn);
            });
        }

        public void ApplyRoutedSes(string sesContent)
        {
            RunOnUiThread(() =>
            {
                var result = new SesStreamParser().Parse(new StringReader(sesContent));
                _backAnnotator.BackAnnotate(_pcbServer, ResolveActiveBoard(), result);
            });
        }
    }
}
