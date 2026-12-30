# MCP Server & API Authentication Internals

Reference invariants for the dedicated MCP server and REST API authentication filter.

## MCP Server Architecture

### Server separation and settings
- Freerouting runs MCP as a **separate server** with its own settings block: `mcp_server`.
- `mcp_server` has independent lifecycle flags and network config: `enabled`, `running`, `http_allowed`, `endpoints`, `cors_origins`.
- MCP authentication config is independent from REST API config: `mcp_server.authentication`.
- MCP tools execute against the REST API using `mcp_server.target_api_base_url`.

### Protocol surface
- Public discovery endpoint: `GET /.well-known/agent.json` (A2A Agent Card).
- JSON-RPC endpoint: `POST /v1/mcp` (`initialize`, `tools/list`, `tools/call`).
- Realtime channels: `GET /v1/mcp/events` (SSE) and `GET /v1/mcp/ws` (WebSocket).
- Tool inventory is generated from OpenAPI (`/openapi/openapi.json`) and exposes nearly all `/v1/*` routes except MCP routes themselves.

### Target API guard
- `mcp_server.target_api_base_url` must point to the REST API base URL.
- It must never point to MCP routes (for example `/v1/mcp` or `/.well-known/*`), otherwise tool calls are rejected with a configuration error.

### Authentication and headers
- MCP request authentication uses the same header conventions as API requests:
  - `Authorization: Bearer <API_KEY>` when auth is enabled.
  - `Freerouting-Profile-ID` (or `Freerouting-Profile-Email`).
  - `Freerouting-Environment-Host` in `<ToolName>/<Version>` format.
- Keep API and MCP authentication paths independent; changing one must not silently change the other.

### Operational hardening invariants
- API and MCP both support configurable fixed-window rate limits:
  - `api_server.rate_limit`
  - `mcp_server.rate_limit`
- MCP and REST responses include `X-Correlation-ID` for request tracing.
- The MCP tool bridge must forward `X-Correlation-ID` to underlying REST calls so logs can be cross-linked.

### Required docs updates when MCP changes
- Update `docs/API/MCP.md` with concrete startup, verification, and troubleshooting steps.
- Update `docs/API/API_v1.md` MCP endpoint tables/examples.
- Update `docs/settings.md` whenever `mcp_server` fields change.
- Update `docs/architecture.md` if package boundaries or data flow changes.

## API Authentication Filter Architecture

### `ApiKeyValidationFilter` bypass invariant (Issue 650)
`ApiKeyValidationFilter` must check `ApiKeyValidationService.getInstance().isAuthenticationEnabled()` **before** rejecting requests that lack an `Authorization: Bearer` header. When authentication is disabled (`authentication.enabled=false`), the filter returns immediately without requiring a header.

### Secure-by-default configuration

| Setting | Old default | Current default | Reason |
|---|---|---|---|
| `ApiAuthenticationSettings.isEnabled` | `false` | **`true`** | Auth off + world-wide bind was a security risk |
| `ApiServerSettings.endpoints` | `https://0.0.0.0:37864` | **`http://127.0.0.1:37864`** | Localhost-only by default; `https://` was misleading |

- **Local EDA plugins (KiCad, EasyEDA):** Bind to `127.0.0.1` only and pass `--api_server.authentication.enabled=false`:
  ```bash
  java -jar freerouting-executable.jar --gui.enabled=false --api_server.enabled=true --api_server.authentication.enabled=false
  ```
- **Remote/cloud deployments:** Keep `authentication.enabled=true` (the default) and explicitly configure `--api_server.endpoints=http://0.0.0.0:37864`.
