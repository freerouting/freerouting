# Freerouting Model Context Protocol (MCP) Guide

This guide describes how to connect Freerouting to LLM-based coding assistants (like Cursor, Cline, or Claude Desktop) using the Model Context Protocol (MCP), and details the step-by-step API/tool workflows required to complete routing jobs.

> **Use the latest release.** For the public API bridge, run `npx -y @freerouting/freerouting-mcp-server` without a version suffix so npm always installs the current package. Pin a specific version only when you need a reproducible CI or production lockfile.

---

## 1. Setup Options

Freerouting offers two setup options for MCP integration, depending on your environment, privacy needs, and use case:

### Option A: Public API via NPX (Online / Quick Start)

This is the simplest way to get started. It requires **no local Freerouting installation or Java JRE**. A tiny, lightweight local Node.js bridge ([@freerouting/freerouting-mcp-server](https://www.npmjs.com/package/@freerouting/freerouting-mcp-server)) is executed to forward your local MCP requests securely to the Freerouting Public API.

#### Client Configurations

##### Cursor (Settings > Features > MCP)
Click **+ New MCP Server** and enter:
- **Name**: `freerouting-mcp`
- **Type**: `command`
- **Command**: `npx -y @freerouting/freerouting-mcp-server`
- **Environment Variables**:
  - `FREEROUTING_API_KEY`: `your_public_api_key_here`

##### Cline / Roo Cline (`cline_mcp_settings.json`)
```json
{
  "mcpServers": {
    "freerouting-mcp": {
      "command": "npx",
      "args": ["-y", "@freerouting/freerouting-mcp-server"],
      "env": {
        "FREEROUTING_API_KEY": "your_public_api_key_here"
      }
    }
  }
}
```

##### Claude Desktop Configuration (`claude_desktop_config.json`)
```json
{
  "mcpServers": {
    "freerouting-mcp": {
      "command": "npx",
      "args": ["-y", "@freerouting/freerouting-mcp-server"],
      "env": {
        "FREEROUTING_API_KEY": "your_public_api_key_here"
      }
    }
  }
}
```

---

### Option B: Local Java Executable (Offline / Self-Hosted)

This option runs the entire routing engine **locally on your machine**. All PCB geometric calculations and trace generation are done locally; no data ever leaves your computer.

#### Client Configurations

##### Cursor (Settings > Features > MCP)
Click **+ New MCP Server** and enter:
- **Name**: `freerouting-mcp`
- **Type**: `command`
- **Command**: `java -jar C:/path/to/freerouting.jar --api_server.enabled=true --api_server.authentication.enabled=false --mcp_server.enabled=true --mcp_server.authentication.enabled=false --mcp_server.stdio=true --gui.enabled=false`

> Download the latest `freerouting-<version>.jar` from the [Releases](https://github.com/freerouting/freerouting/releases) page and use its path above.

> **Note:** `--mcp_server.stdio=true` must be passed as a CLI argument (or set via the `FREEROUTING__MCP_SERVER__STDIO=true` environment variable). Setting `mcp_server.stdio` only in `freerouting.json` has no effect because the stdout redirect must happen before logging is initialised — if you do so, a warning will be printed to the log.

##### Cline / Roo Cline (`cline_mcp_settings.json`)
```json
{
  "mcpServers": {
    "freerouting-mcp": {
      "command": "java",
      "args": [
        "-jar",
        "C:/path/to/freerouting.jar",
        "--api_server.enabled=true",
        "--api_server.authentication.enabled=false",
        "--mcp_server.enabled=true",
        "--mcp_server.authentication.enabled=false",
        "--mcp_server.stdio=true",
        "--gui.enabled=false"
      ]
    }
  }
}
```

---

## 2. MCP Routing Workflow

When executing routing tasks, LLMs must invoke the Freerouting MCP tools in a structured state-machine sequence to complete the routing job correctly.

### Tool result shape

`tools/list` advertises an `outputSchema` for every tool. A successful `tools/call` returns that object as `structuredContent`, in addition to the existing text `content`.

- Generated REST tools (`get_system_status`, `enqueue_job`, and the other OpenAPI tools) use `{status, contentType, body}`. `status` is the HTTP status and `body` is the parsed response. The same envelope is returned when the bridged call completes with an HTTP error.
- Custom tools use the inner body: `encode_base64` returns `{base64}`, `decode_base64` returns `{text}`, and `upload_job_input_from_local_file` / `download_job_output_to_local_file` return `{message}`. When the call fails and the payload does not match that schema, the result sets `isError` and omits `structuredContent`.
- The NPX stdio bridge handles the two local-file tools itself and follows the same `{message}` rule. Every other `tools/call` is forwarded to the MCP server unchanged. API authentication and MCP authentication stay independent: the bridge sends `Authorization` only when `FREEROUTING_API_KEY` is set.

### Preferred 1-Turn Workflow: `autoroute_board`

For modern AI coding assistants (e.g. Cursor, Claude Desktop), Freerouting provides a composite single-turn tool:

```mermaid
graph TD
    Agent[AI Agent] -->|autoroute_board (file_path or file_content)| Freerouting[Freerouting Engine]
    Freerouting -->|1 Turn: Routed SES + DRC Diagnostics + Stats| Agent
```

- **Tool:** `autoroute_board`
- **Arguments** (all inside `body`, for example `{"body": {"file_path": "C:/Work/board.dsn", "output_formats": ["SES", "DRC_SUMMARY"]}}`):
  - `file_path` (or `file_content`): Primary design file path or text.
  - `rules_path` (or `rules_content`): Optional custom `.rules` file path or text.
  - `session_path` (or `session_content`): Optional initial routing `.ses` or KiCad `.json`.
  - `output_formats`: List of desired output representations (`["SES", "DRC_SUMMARY"]`).
  - `timeout_seconds`: Routing budget limit.
- **Benefit:** Reduces conversational turn latency from 6-7 round-trips to **1 single turn**, while automatically retrieving diagnostic DRC summaries without polluting context with raw trace coordinate blobs.

---

### Step-by-Step Multi-Turn Workflow (Alternative)
- Call `create_session` to initialize a routing session.
- Returns the session `id` (e.g. `123e4567-e89b-12d3-a456-426614174000`).

#### Step 2: Enqueue Job (`enqueue_job`)
- Call `enqueue_job` with the session id from Step 1 as `body.session_id`: `{"body": {"session_id": "<sessionId>"}}`.
- Returns the job `id`; later steps call it `jobId`.

#### Step 3: Upload Design File

##### Option A: Direct Filesystem Upload (Highly Recommended)
- Call `upload_job_input_from_local_file` with the `jobId` and the absolute or relative `filePath` to the design file on your local machine (e.g., `C:/Work/board.dsn`).
- **Benefit**: The MCP server handles file system reading and Base64 encoding in-memory locally. The file content is never loaded into the LLM's context window, preserving tokens and improving speed.

##### Option B: Manual Base64 Upload (Alternative)
- **Encode**: It is recommended to use the local `encode_base64` tool to convert your plain-text board file (typically a `.dsn` Specctra file) into a Base64-encoded string. Prefer this over running external shell commands (like PowerShell or `base64`).
- **Upload**: Call `upload_job_input_file` with `path.jobId` and the generated Base64 string under `body.data`.

#### Step 3.5 (Optional): Update Settings or Rules (`update_job_settings` or `.rules` upload)
- Call `update_job_settings` with `path.jobId` and the settings to change in `body` if you need to override default clearance classes, passes, or optimizer settings. Settings use their JSON names, for example `{"path": {"jobId": "<jobId>"}, "body": {"autorouter": {"max_passes": 2}}}`; `get_effective_settings` shows the names and the values in effect.
- If a `.rules` file is available, it can also be submitted via the API (`POST /v1/jobs/{jobId}/rules`) to supply custom design rules, net classes, clearances, and layer routing costs.
- If the design was exported by KiCad, its `.kicad_dru` (custom design rules), `.kicad_pro` (project) and `.kicad_pcb` (board) carry what the DSN file lacks, as with `-de` on the command line. Give each one to `upload_job_input_from_local_file`, which recognizes them by their extension, or Base64-encoded to `upload_job_kicad_file` with its `filename` (`POST /v1/jobs/{jobId}/kicad`). Files next to the design are never loaded on their own.

#### Step 4: Start and Poll the Job (`start_job` & `get_job_details`)
- **Start**: Call `start_job` with `path.jobId`: `{"path": {"jobId": "<jobId>"}}`.
- **Poll**: Repeatedly call `get_job_details` (also with `path.jobId`) to monitor the routing progress.
  - **Important Polling Guideline**: Call `get_job_details` with a **polling interval of 2 to 5 seconds** (e.g., sleep 3 seconds between calls). This prevents overloading the local or public server endpoints while maintaining responsive feedback.
  - **Real-Time Logs**: Alternatively, for instant, granular routing feedback, you can stream routing log events via the `stream_job_logs` endpoint.
  - Continue polling until the job `state` is `COMPLETED`, or one of the other final states: `TIMED_OUT`, `CANCELLED`, `TERMINATED` (an error) or `INVALID`.

#### Step 5: Retrieve Output

##### Option A: Direct Filesystem Download (Highly Recommended)
- Call `download_job_output_to_local_file` with the `jobId` and the `filePath` where the routed output Specctra SES layout should be saved on your local disk.
- **Benefit**: The MCP server downloads the Base64 result, decodes it in-memory, and writes it directly to disk. Large layout content never enters the LLM's context window.

##### Option B: Manual Base64 Download (Alternative)
- **Download**: Once status is `COMPLETED`, call `download_job_output_file` to retrieve the routed Specctra SES layout. It is returned as a Base64-encoded string.
- **Decode**: It is recommended to use the local `decode_base64` tool to convert the Base64 string back into a plain-text Specctra SES format to write to disk, rather than running external shell commands.

---

## 3. Customizing Environment Variables (Advanced)

Both the NPX bridge and the Local Java MCP server support environment variables to configure authentication and user profile details.

### Underscore Configurations
To prevent confusion, both **single underscore** (convention in Python CLI) and **double underscore** (standard configuration structure hierarchy within the Java application) variables are supported:
- Profile ID: `FREEROUTING_PROFILE_ID` or `FREEROUTING__PROFILE__ID`
- Profile Email: `FREEROUTING_PROFILE_EMAIL` or `FREEROUTING__PROFILE__EMAIL`
- Environment Host: `FREEROUTING_ENVIRONMENT_HOST` or `FREEROUTING__ENVIRONMENT__HOST`
- API Key: `FREEROUTING_API_KEY` (NPX mode only)
- API URL: `FREEROUTING_API_URL` (NPX mode only, default is `https://api.freerouting.app/v1/mcp`)
- MCP debug log: `FREEROUTING_MCP_DEBUG` (NPX mode only; writes to `~/.freerouting/mcp-debug.log` when `true` or `1`)

### Precedence and Default Behaviors

#### Profile ID (`Freerouting-Profile-ID`)
1. Resolves first to environment variables if provided.
2. If not defined:
   - **NPX Mode**: Checks `~/.freerouting/profile_id` on the user's home directory. If it doesn't exist, a new GUID is generated once and saved there to persist across sessions.
   - **Local Self-Hosted Mode**: Resolves to the local `userId` stored in `freerouting.json`.
3. Defaults to `00000000-0000-0000-0000-000000000000` if resolving fails.

#### Profile Email (`Freerouting-Profile-Email`)
1. Resolves first to environment variables if provided.
2. If not defined:
   - **Local Self-Hosted Mode**: Resolves to the local `userEmail` stored in `freerouting.json`.
   - **NPX Mode**: The header is omitted.

#### Environment Host (`Freerouting-Environment-Host`)
1. Resolves first to environment variables if provided.
2. If not defined, it is **dynamically detected** from the MCP client's `initialize` handshake details (e.g. `Cursor/0.45.0` or `Roo-Cline/3.2.0`), working seamlessly in both modes.
3. Falls back to `MCP-Client/1.0`.

---

## 4. Example User Prompts for LLMs

Below are several example prompts you can use to instruct an LLM connected via the Freerouting MCP server to perform auto-routing with varying parameters:

### Example 1: Basic Routing
> **Prompt**: "Could you route the board `fixtures/Issue313-FastTest.dsn` using Freerouting MCP and save the output as `fixtures/Issue313-FastTest.ses`?"
>
> *How the LLM executes this:*
> 1. Call `create_session` and `enqueue_job`.
> 2. Call `upload_job_input_from_local_file` pointing to the absolute path of `fixtures/Issue313-FastTest.dsn`.
> 3. Call `start_job`.
> 4. Poll `get_job_details` every 3 seconds until completed.
> 5. Call `download_job_output_to_local_file` to save the results directly to `fixtures/Issue313-FastTest.ses`.

### Example 2: Bounded Passes, Timeout, and Optimizer Disabled
> **Prompt**: "Could you route the board `fixtures/Issue313-FastTest.dsn`? Limit the number of passes to 2, disable the optimizer, and set the job timeout to 5 minutes."
>
> *How the LLM executes this:*
> 1. Create a session and enqueue a job.
> 2. Call `upload_job_input_from_local_file` to upload the design.
> 3. Call `update_job_settings` with the following parameters:
>    ```json
>    {
>      "path": { "jobId": "<jobId>" },
>      "body": {
>        "autorouter": { "max_passes": 2 },
>        "job_timeout": "00:05:00",
>        "optimizer": { "enabled": false }
>      }
>    }
>    ```
> 4. Start the job and poll `get_job_details` at 2-5 second intervals.
> 5. Download the result to local disk via `download_job_output_to_local_file`.

### Example 3: Customized Clearance and Multi-pass Optimization
> **Prompt**: "Route the board at `C:/Work/my_board.dsn`. Set the copper-to-edge clearance to 400 micrometers, run 10 passes, and save the routed output to `C:/Work/my_board.ses`."
>
> *How the LLM executes this:*
> 1. Create a session and enqueue a job.
> 2. Call `upload_job_input_from_local_file` with the path.
> 3. Call `update_job_settings` with:
>    ```json
>    {
>      "path": { "jobId": "<jobId>" },
>      "body": {
>        "copper_to_edge_clearance_um": 400.0,
>        "autorouter": { "max_passes": 10 }
>      }
>    }
>    ```
> 4. Start and poll the job.
> 5. Download output via `download_job_output_to_local_file` to `C:/Work/my_board.ses`.
