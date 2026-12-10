# Altium Designer Integration (Daemon + Shared Web UI)

This directory provides the .NET 8 daemon and Shared Web UI host layer for the Altium Designer integration ([#856](https://github.com/freerouting/freerouting/issues/856), [#1321](https://github.com/freerouting/freerouting/issues/1321)):

- `Freerouting.Altium.Daemon/` — Offline `freerouting-cli.exe` resolver, Windows Named Pipe NDJSON client (`--cli.daemon=pipe`), loopback HTTP + WebSocket host (`LoopbackWebUiHost`), and `AltiumSessionBridge` (`IAltiumBoardBridge`) for docked `WebView2` or companion browser fallback.
- `Freerouting.Altium.Daemon.Tests/` — `xUnit` verification for binary resolution, loopback token security, and `integrations/shared/contracts/` conformance.

PR #1207's `PcbDocExtractor` and `PcbDocBackAnnotator` plug directly into `IAltiumBoardBridge`, replacing WinForms dialogs and Java JAR execution.
