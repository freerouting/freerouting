using System;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using Freerouting.Altium.Core.Dsn;
using Freerouting.Altium.Core.Ses;
using Freerouting.Altium.Daemon;
using Freerouting.Altium.Extension.BackAnnotation;
using Freerouting.Altium.Extension.Extraction;
using Freerouting.Altium.Extension.Sdk;

namespace Freerouting.Altium.Extension.Commands
{
    /// <summary>
    /// Adapts Altium's IPCB_Board (via PcbDocExtractor &amp; PcbDocBackAnnotator) to IAltiumBoardBridge.
    /// </summary>
    public sealed class AltiumBoardBridge : IAltiumBoardBridge
    {
        private readonly IPCB_Board _board;
        private readonly PcbDocExtractor _extractor = new PcbDocExtractor();
        private readonly PcbDocBackAnnotator _backAnnotator = new PcbDocBackAnnotator();

        public string HostVersion { get; }

        public AltiumBoardBridge(IPCB_Board board, string hostVersion = "AD")
        {
            _board = board ?? throw new ArgumentNullException(nameof(board));
            HostVersion = hostVersion;
        }

        public JsonObject GetBoardContext()
        {
            var model = _extractor.Extract(_board, shelvePolygons: false);
            var layers = new JsonArray(model.Layers.Select(l => (JsonNode)new JsonObject
            {
                ["name"] = l.Name,
                ["type"] = l.Type.ToString().ToLowerInvariant(),
            }).ToArray());
            var nets = new JsonArray(model.Nets.Select(n => (JsonNode)JsonValue.Create(n.Name)!).ToArray());
            var components = new JsonArray(model.Placements.Select(p => (JsonNode)JsonValue.Create(p.Designator)!).ToArray());
            return new JsonObject
            {
                ["name"] = model.DesignName,
                ["layers"] = layers,
                ["nets"] = nets,
                ["components"] = components,
                ["selected_nets"] = new JsonArray(),
                ["selected_components"] = new JsonArray(),
            };
        }

        public (string DesignName, string DsnContent) ExtractBoardDsn()
        {
            var model = _extractor.Extract(_board, shelvePolygons: true);
            using var sw = new StringWriter();
            new DsnStreamWriter().Write(model, sw);
            return ($"{model.DesignName}.dsn", sw.ToString());
        }

        public void ApplyRoutedSes(string sesContent)
        {
            var result = new SesStreamParser().Parse(new StringReader(sesContent));
            _backAnnotator.Apply(_board, result);
        }
    }
}
