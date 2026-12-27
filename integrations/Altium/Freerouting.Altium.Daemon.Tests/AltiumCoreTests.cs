using Freerouting.Altium.Core.Dsn;
using Freerouting.Altium.Core.Model;
using Freerouting.Altium.Core.Ses;
using Xunit;

namespace Freerouting.Altium.Daemon.Tests;

public class AltiumCoreTests
{
    [Fact]
    public void DsnStreamWriter_EmitsLosslessCoordsRulesAndRotatedPadPolygon()
    {
        Assert.Equal("1.2500", IndentStreamWriter.FormatCoord(12500));
        Assert.Equal("-3.5000", IndentStreamWriter.FormatCoord(-35000));

        var model = new BoardModel("AltiumTestBoard");
        model.Layers.Add(new LayerInfo("TopLayer", LayerType.Signal, 1));
        model.Layers.Add(new LayerInfo("BottomLayer", LayerType.Signal, 2));

        var smdPad = new PadstackInfo("SMD_45", 0, false);
        smdPad.Shapes.Add(new PadstackShape("TopLayer", PadShapeKind.Rectangular, 400000, 200000, 45.0));
        model.Padstacks.Add(smdPad);

        var viaPad = new PadstackInfo("Via_240000_120000", 120000, true);
        viaPad.Shapes.Add(new PadstackShape("TopLayer", PadShapeKind.Round, 240000, 240000));
        viaPad.Shapes.Add(new PadstackShape("BottomLayer", PadShapeKind.Round, 240000, 240000));
        model.Padstacks.Add(viaPad);

        model.Rules.DefaultClearance = 100000;
        model.Rules.DefaultWidth = 100000;
        model.Rules.DefaultViaPadstack = "Via_240000_120000";

        var net = new NetInfo("VCC");
        net.PinReferences.Add("U1-1");
        model.Nets.Add(net);

        using var sw = new StringWriter();
        new DsnStreamWriter().Write(model, sw);
        var dsn = sw.ToString();

        Assert.Contains("(polygon TopLayer 0", dsn);
        Assert.Contains("(freerouting_drill_diameter 12.0000)", dsn);
        Assert.Contains("(clearance 10.0000 (type default_clearance))", dsn);
    }

    [Fact]
    public void SesStreamParser_ParsesRoutedWiresAndVias()
    {
        const string ses = """
            (session "AltiumTestBoard"
              (base_design "AltiumTestBoard.dsn")
              (routes
                (resolution um 10)
                (network_out
                  (net "VCC"
                    (wire (path TopLayer 2500 10000 20000 30000 20000))
                    (via Via_240000_120000 30000 20000)
                  )
                )
              )
            )
            """;

        var parsed = new SesStreamParser().Parse(new StringReader(ses));
        Assert.Single(parsed.Wires);
        Assert.Single(parsed.Vias);
        Assert.Equal("VCC", parsed.Wires[0].NetName);
        Assert.Equal("TopLayer", parsed.Wires[0].LayerName);
    }

    [Fact]
    public void WiringScopeEmitter_RespectsIsLockedForWiresAndVias()
    {
        var model = new BoardModel("ESP32 RF-Board");
        model.Layers.Add(new LayerInfo("TopLayer", LayerType.Signal, 1));
        model.Layers.Add(new LayerInfo("BottomLayer", LayerType.Signal, 2));

        var unlockedWire = new WireModel("SIG1", "TopLayer", 100000, isLocked: false);
        unlockedWire.Vertices.Add(new Point2D(0, 0));
        unlockedWire.Vertices.Add(new Point2D(100000, 0));
        model.PreExistingWires.Add(unlockedWire);

        var lockedWire = new WireModel("PWR", "TopLayer", 200000, isLocked: true);
        lockedWire.Vertices.Add(new Point2D(0, 50000));
        lockedWire.Vertices.Add(new Point2D(100000, 50000));
        model.PreExistingWires.Add(lockedWire);

        model.PreExistingVias.Add(new ViaModel("SIG1", "Via_240000_120000", new Point2D(100000, 0), isLocked: false));
        model.PreExistingVias.Add(new ViaModel("GND", "Via_240000_120000", new Point2D(200000, 0), isLocked: true));

        using var sw = new StringWriter();
        new DsnStreamWriter().Write(model, sw);
        var dsn = sw.ToString();

        Assert.Contains("(pcb \"ESP32 RF-Board\"", dsn);
        Assert.Contains("(net SIG1) (type route))", dsn);
        Assert.Contains("(net PWR) (type fix))", dsn);
        Assert.Contains("(via Via_240000_120000 10.0000 0.0000 (net SIG1) (type route))", dsn);
        Assert.Contains("(via Via_240000_120000 20.0000 0.0000 (net GND) (type fix))", dsn);
    }
}
