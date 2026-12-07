<p align="center">
<img src="https://raw.githubusercontent.com/freerouting/freerouting/master/assets/social_preview/freerouting_social_preview_1280x960_v2.png" alt="Freerouting" title="Freerouting" align="center">
</p>
<h1 align="center">Freerouting</h1>
<h5 align="center">Freerouting is an advanced autorouter for all PCB programs that support the standard Specctra or Electra DSN interface.</h5>

<p align="center">
    <a href="https://github.com/freerouting/freerouting/releases"><img src="https://img.shields.io/github/v/release/freerouting/freerouting" alt="Release version" /></a>
    <img src="https://img.shields.io/github/downloads/freerouting/freerouting/total" alt="Downloads"/>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/freerouting/freerouting" alt="License"/></a>
	<a href="https://github.com/freerouting/freerouting/blob/master/docs/code_of_conduct.md"><img src="https://img.shields.io/badge/Contributor%20Covenant-2.1-4baaaa.svg" alt="Contributor Covenant" /></a>
</p>

<br/>

[**Download installers for Windows, Linux, and macOS here.**](https://github.com/freerouting/freerouting/releases)

> [!WARNING]
> **Security Advisory: OpenJDK `CVE-2026-114938` ("Java4Shell")**
>
> On November 17, 2026, a critical remote code execution vulnerability (`CVE-2026-114938`) was disclosed in OpenJDK `>= 17.0.6` affecting x86-64 CPUs with AVX-512 VBMI support when decoding untrusted Base64 input. Because the Freerouting REST API decodes Base64-encoded board and rules payloads, self-hosted API deployments running an unpatched JVM on affected hardware are at risk.
>
> Within a few hours of the patched Eclipse Temurin 25 (`jdk-25.0.5.1+2`) runtime becoming available on Docker Hub on November 20, 2026, I rebuilt and republished the official Docker images (`ghcr.io/freerouting/freerouting:latest`, `:2.5.0`, and `:nightly`).
>
> **Recommended actions:**
> - **Docker / self-hosted API users:** Pull the updated image and restart your container (`docker pull ghcr.io/freerouting/freerouting:latest` or `:nightly`), then confirm `docker run --rm --entrypoint java ghcr.io/freerouting/freerouting:latest -version` reports `25.0.5.1+2` or newer. If you cannot update immediately, set `JAVA_TOOL_OPTIONS=-XX:-UseBASE64Intrinsics` as a temporary mitigation.
> - **Standalone JAR users:** Update your local Java runtime to a patched OpenJDK build (e.g., Eclipse Temurin `25.0.5.1+2` or newer).
> - **Desktop installer users (GUI / local CLI):** Standard offline desktop usage is not remotely exposed unless you run Freerouting with `--api_server.enabled=true` reachable over a network. The next release's bundled installers will include the patched runtime.

<br/>

> [!IMPORTANT]
> **Project Maintenance and Community Update**
>
> Dear fellow PCB designers and makers,
>
> I have been maintaining Freerouting since January 2020, and first and foremost, a heartfelt thank you to the active members of the community—your passion, contributions, and discussions are truly what keep me motivated.
>
> To be completely candid about my time and the project's funding: in the last 28 days alone, Freerouting had over 332,000 active users, but currently only 4 financial supporters, bringing in just $40 in donations. That is not enough to cover my monthly bills for the AI coding agents that power development, and I will continue paying the difference out of my own pocket.
>
> Because of this, I need to set healthy boundaries and limit my time on the project to around 4 hours per week. Fortunately, Freerouting has matured to a point where it is already good enough for the vast majority of everyday PCB designs. With my limited hours, I will be focusing my energy where it counts most:
>
> - **Pull Requests over Issues:** Reviewing PRs will always take precedence over investigating open issues. Within the codebase, the core routing engine and DRC take priority over integrations and GUI adjustments.
> - **Sponsors and Support:** [Silver and Gold sponsors](https://www.freerouting.app/donate.html) are welcome to contact me directly; I will gladly prioritize their issues and pull requests. Beyond that, I simply do not have the bandwidth for individual technical support or troubleshooting queries.
> - **API Keys:** New API key requests will be reviewed and approved once a week after I manually check the applicants.
> - **Releases:** Official releases will be spaced further apart, likely once every 2 to 3 months.
>
> On the bright side, the foundation is solid, and active community involvement can make a huge difference. If you would like to help keep open-source autorouting moving forward, the best ways to get involved are submitting pull requests, sharing reproducible bug reports with sample design files, or [backing the project financially](https://www.freerouting.app/donate.html). I am always excited to review good code and collaborate with fellow engineers.
>
> Warm regards and happy routing,<br/>
> Andras

## Introduction

Freerouting is a versatile PCB autorouter that works with any PCB design software supporting the standard Specctra or Electra DSN interface. It imports `.dsn` files generated by your CAD software and exports routed `.ses` session files.

## Getting started

You can interact with Freerouting using the Graphical User Interface ([GUI](#graphical-user-interface-gui)), the Command Line Interface ([CLI](#command-line-interface-cli)), or the Freerouting [API](#freerouting-api). All interfaces support command-line arguments to set input/output files or modify settings.

Integrations are available with:

- [KiCad](https://www.kicad.org/)
- [Autodesk Fusion](https://www.autodesk.com/products/fusion-360/overview)
- [Target3001!](https://ibfriedrich.com/en/index.html)
- [EasyEDA](https://www.easyeda.com/)
- [tscircuit](https://tscircuit.com/)
- [pcb-rnd](https://www.pcb-rnd.com/)

[Click here for more details](docs/integrations.md).

### Graphical User Interface (GUI)

1) **Launch Freerouting**: Upon launching, you'll see the main interface.
   ![image](https://github.com/user-attachments/assets/4086cd74-313e-4d17-8e25-5e006497e566)

2) **Open Your Design**: Go to `File` > `Open...` and select your `.dsn` input file.
   ![image](https://github.com/user-attachments/assets/25907be1-fde9-44b1-addf-510f30b3ff89)

3) **Start Autorouting**: Click the `Magic Wand` icon to begin the autorouting process.
   ![image](https://github.com/user-attachments/assets/e104cd3a-00b9-49a5-8f28-3b803e79d973)

4) **Monitor Progress**: Watch the routing progress visually in the board editor and numerically in the footer.
   ![image](https://github.com/user-attachments/assets/e553f98c-143d-46ea-8cc1-90348c9cc379)

5) **Completion**: Wait for the autorouter to finish all passes. This may take from a few minutes to several hours.

6) **Save Your Routed Board**: Go to `File` > `Save as...` to save your routed board as a `.ses` file.
   ![image](https://github.com/user-attachments/assets/355a1cb2-b2e8-46b5-aec0-4979748bd57a)

### Command Line Interface (CLI)

When using the CLI, you'll work with an input file (e.g., Specctra `.dsn`) exported from your EDA tool. Freerouting will autoroute unconnected nets and save the results for re-import into your EDA (e.g., as a Specctra `.ses` file).

Common command-line arguments:

- `-de [design input file]`: Load a Specctra design file (`.dsn`) at startup.
- `-do [design output file]`: Save a Specctra session file (`.ses`) after routing.
- `-l [language]`: Set the language (e.g., `en` for English, `de` for German).
- `--router.autorouter.ignore_net_classes=[net class names]`: Ignore specified net classes during routing.
- `-help`: Display help information.
- `--version`: Print the version and exit.

**Example Command:**

```bash
java -jar path/to/freerouting.jar -de MyBoard.dsn -do MyBoard.ses --router.autorouter.ignore_net_classes=GND,VCC
```

Download the latest `freerouting-<version>.jar` from the [Releases page](https://github.com/freerouting/freerouting/releases) and substitute its path above.

This command routes `MyBoard.dsn`, ignores the `GND` and `VCC` net classes, and outputs `MyBoard.ses`.

For more details (including headless mode), see the [CLI documentation](docs/command_line_arguments.md).

### Freerouting API

Freerouting offers public API endpoints for PCB routing. The API root is `https://api.freerouting.app/v1`. Check the service status at [`/system/status`](https://api.freerouting.app/v1/system/status).

To access full functionality, request access on the [Freerouting website](https://www.freerouting.app/).

Please note that the Freerouting API and [its documentation](docs/API/API_v1.md) are in beta and may change.

The official Freerouting client SDK currently supports **Python** (maintained in the separate [`freerouting-python-client`](https://github.com/freerouting/freerouting-python-client) repository; install the latest release with `pip install freerouting-client`). This repository also provides OpenAPI-based SDK generation scripts in `scripts/sdk/` for JavaScript, C#, and C++ scaffolding, including `scripts/sdk/regenerate-all.ps1` for one-command scaffold refreshes.

You can also **self-host the Freerouting API** on your own machine or server. See the [Self-Hosting Guide](docs/self-hosting.md) for step-by-step instructions using Docker or a plain Java JRE.

### Model Context Protocol (MCP)

Freerouting supports the Model Context Protocol (MCP) to integrate directly with AI coding assistants (like Cursor, Cline, or Claude Desktop), allowing the AI to query system status and auto-route boards on your behalf.
- **Online Quick Start (Public API)**: Runs instantly via [`npx -y @freerouting/freerouting-mcp-server`](https://www.npmjs.com/package/@freerouting/freerouting-mcp-server) (always fetches the latest release) without requiring a local Java installation.
- **Offline Mode (Local Executable)**: Runs the entire routing engine locally on your machine for complete privacy.

See the [MCP Guide](docs/API/MCP.md) for detailed configuration steps.

### Telemetry & Privacy

Freerouting supports two telemetry tiers and a strict offline mode (see the [Privacy Policy](https://www.freerouting.app/privacy.html) for full details):

- **Basic Telemetry (Default: On, Anonymous)**: Sends stateless technical and routing metrics (app version, OS, Java version, execution mode, board layer/net counts, pass counts, runtime, and completion status) to `https://api.freerouting.app/v1/telemetry/track` (stored in Google BigQuery for up to 365 days). It does **not** send a persistent profile ID, email, command-line arguments, file paths, or filenames. Disable with `--usage_and_diagnostic_data.basic_telemetry=false`.
- **Extended Telemetry (Default: Off, Opt-In, Pseudonymous)**: When explicitly enabled (`--usage_and_diagnostic_data.extended_telemetry=true` or in GUI User Settings), associates events with your persistent profile ID to help track multi-session diagnostics.
- **Offline Mode**: Pass `--feature_flags.offline_mode=true` to guarantee zero outbound network connections (disables all telemetry and version checks, and leaves `freerouting.json` untouched).

## Running Freerouting using Java JRE

Installers are available for Windows x64, Linux x64, and macOS. For other systems, you can run the platform-independent `.jar` file if you have Java JRE installed.

**Steps:**

1. **Download the JAR File**: Get the latest `.jar` from the [Releases page](https://github.com/freerouting/freerouting/releases).

2. **Install Java JRE**: Download and install [Java JRE](https://adoptium.net/temurin/releases/).

   - Choose your operating system and architecture.
   - Select `JRE` as the package type.
   - Choose version `25`.

3. **Run Freerouting**:

   ```bash
   java -jar path/to/freerouting.jar
   ```

   Use the latest `freerouting-<version>.jar` from the [Releases page](https://github.com/freerouting/freerouting/releases).

   **Note for macOS Users**: Launch Freerouting from the Terminal; starting from Finder is not supported.

## Docker Image on GitHub Container Registry (GHCR)

Freerouting Docker images for stable releases (`latest` and version tags) and development (`nightly`) builds are available from [ghcr.io/freerouting/freerouting](https://ghcr.io/freerouting/freerouting). **Prefer the `latest` tag** unless you need a pinned version for reproducibility. The image is a multi-platform manifest supporting:

- `linux/amd64` — x86-64 servers, PCs, most cloud VMs
- `linux/arm64` — Apple Silicon, AWS Graviton, Raspberry Pi 4/5 with 64-bit OS
- `linux/arm/v7` — Raspberry Pi 2/3/4 with 32-bit OS, Umbrel, CasaOS, and other ARMv7 home-server stacks

Docker automatically selects the correct variant for your hardware. For full setup instructions — including Docker Compose examples, network configuration, and running without Docker — see the **[Self-Hosting Guide](docs/self-hosting.md)**.

## Contributing

I ❤️ all contributors — this project wouldn't be possible without you!

- **Report Issues**: Found a bug or have an idea? Open an [issue](https://github.com/freerouting/freerouting/issues).
- **Contribute Code**: Submit fixes and enhancements via [pull requests](https://github.com/freerouting/freerouting/pulls).
- **Guidelines**: Check out the [Contribution Guide](docs/CONTRIBUTING.md) and [Developer Documentation](docs/developer.md). Router and optimizer board scores are documented in [docs/scoring.md](docs/scoring.md).

## Connect & Community

I'd love to stay connected! You can reach out, follow updates, or join discussions through any of these channels:

- **Freerouting on X (Twitter)**: [@freeroutingPCB](https://x.com/freeroutingPCB)
- **Personal X (Twitter)**: [@andrasfuchs](https://x.com/andrasfuchs)
- **LinkedIn**: [Andras Fuchs](https://www.linkedin.com/in/andrasfuchs/)
- **Email**: [info@freerouting.app](mailto:info@freerouting.app)
- **Discussions**: [GitHub Discussions](https://github.com/freerouting/freerouting/discussions)

## 🙏 Support the Project

**If you'd like to support the project financially, [please consider sponsoring the project](https://github.com/sponsors/andrasfuchs).**

**Every contribution, no matter how small, is greatly appreciated!**

[![Sponsor](https://img.shields.io/badge/Sponsor%20the%20project-✨-darkgreen?style=for-the-badge&logo=github)](https://github.com/sponsors/andrasfuchs)
