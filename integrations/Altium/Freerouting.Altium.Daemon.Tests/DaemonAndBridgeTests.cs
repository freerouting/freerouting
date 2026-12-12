using System.Net;
using System.Text.Json.Nodes;
using Freerouting.Altium.Daemon;
using Xunit;

namespace Freerouting.Altium.Daemon.Tests;

public class DaemonAndBridgeTests
{
    private static string FindRepoRoot()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !Directory.Exists(Path.Combine(dir.FullName, "integrations", "shared")))
        {
            dir = dir.Parent;
        }
        return dir?.FullName ?? throw new DirectoryNotFoundException("Repo root not found");
    }

    [Fact]
    public void ResolveCliBinary_PrefersExplicitThenBundled()
    {
        var tempDir = Directory.CreateTempSubdirectory("fr_altium_bin_test");
        var previousEnv = Environment.GetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH");
        try
        {
            Environment.SetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH", null);
            var binDir = Path.Combine(tempDir.FullName, "bin", "windows-x64");
            Directory.CreateDirectory(binDir);
            var bundled = Path.Combine(binDir, "freerouting-cli.exe");
            File.WriteAllText(bundled, "stub");

            Assert.Equal(Path.GetFullPath(bundled), NamedPipeDaemonClient.ResolveCliBinary(tempDir.FullName));

            var explicitFile = Path.Combine(tempDir.FullName, "custom-cli.exe");
            File.WriteAllText(explicitFile, "override");
            Assert.Equal(
                Path.GetFullPath(explicitFile),
                NamedPipeDaemonClient.ResolveCliBinary(tempDir.FullName, explicitFile));
        }
        finally
        {
            Environment.SetEnvironmentVariable("FREEROUTING__PLUGIN__CLI_PATH", previousEnv);
            tempDir.Delete(recursive: true);
        }
    }

    [Fact]
    public async Task LoopbackWebUiHost_RequiresTokenAndServesSharedWebUi()
    {
        var repoRoot = FindRepoRoot();
        var webUiDir = Path.Combine(repoRoot, "integrations", "shared", "web-ui");

        await using var host = new LoopbackWebUiHost(webUiDir, (_, _) => { });
        var url = host.Start();

        using var client = new HttpClient();
        var unauth = await client.GetAsync($"http://127.0.0.1:{host.Port}/index.html");
        Assert.Equal(HttpStatusCode.Unauthorized, unauth.StatusCode);

        var auth = await client.GetAsync(url);
        Assert.Equal(HttpStatusCode.OK, auth.StatusCode);
        var html = await auth.Content.ReadAsStringAsync();
        Assert.Contains("Freerouting", html);
    }

    [Fact]
    public void SharedContractVectors_AreValidJsonEnvelopes()
    {
        var repoRoot = FindRepoRoot();
        var contractsDir = Path.Combine(repoRoot, "integrations", "shared", "contracts");
        var daemonVec = JsonNode.Parse(File.ReadAllText(Path.Combine(contractsDir, "daemon-ndjson-vectors.json")))!.AsObject();
        var uiVec = JsonNode.Parse(File.ReadAllText(Path.Combine(contractsDir, "ui-bridge-vectors.json")))!.AsObject();

        Assert.Equal(1, daemonVec["protocol_version"]!.GetValue<int>());
        Assert.Equal(1, uiVec["protocol_version"]!.GetValue<int>());
    }
}
