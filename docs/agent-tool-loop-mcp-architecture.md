# MineAgent Agent Tool Loop and MCP Architecture

This document records the first complete MineAgent agent bridge implemented in the Fabric mod. The goal is to keep the model/provider layer replaceable, keep Minecraft world edits on the server thread, and make every tool call pass through the existing sandbox and geometry edit services.

For the current project-wide implementation ledger, see `docs/current-implementation-status.md`.

## Current Scope

Implemented path:

1. Player runs `//mineagent web` (alias `host`) for the browser host, or `//mineagent` for the local MCP host.
2. Player selects a sandbox with `//mineagent tool`, or explicitly chooses `//mineagent permission full` for no spatial edit boundary.
3. Player configures an in-memory provider session through the UI or command fallback:
   - `//mineagent config openai <model> <api_key>`
   - `//mineagent config claude <model> <api_key>`
4. Player starts the loop:
   - `//mineagent agent start <task>`
   - `//mineagent agent openai <task>`
   - `//mineagent agent claude <task>`
5. MineAgent starts without automatic captures. The model requests explicit perspective/parallel/depth/section viewpoints as needed; the existing post-edit cadence remains mandatory in the built-in host.
6. MineAgent sends the built-in host tool schema (`mineagent_update_plan`) plus the stable MineAgent MCP tool schemas to the model, receives one or more tool calls, validates the batch policy, executes permitted calls sequentially on the Minecraft server thread/client capture path, returns JSON tool results, attaches capture images to the next model request when available, and repeats until the model returns final text or the player declines a continuation request.

Environment-variable alternative:

- OpenAI: `OPENAI_API_KEY` + `MINEAGENT_OPENAI_MODEL`
- Claude: `ANTHROPIC_API_KEY` + `MINEAGENT_CLAUDE_MODEL`

API keys configured through commands are kept in memory only. They are not persisted to disk. Minecraft commands may still be logged by the game/server, so environment variables are preferred outside private local testing.

The UI path avoids typing keys into chat, but keys still live in client/server process memory for the current session.

## Reference Architecture Borrowed

`git-reference/mcp-agent`:

- `src/mcp_agent/agents/agent.py`: Agent object owns instructions, server names, local functions, and the attached LLM.
- `src/mcp_agent/mcp/mcp_aggregator.py`: Aggregates tools from multiple MCP servers, namespaces names, lists tools, and routes tool calls by name.
- `src/mcp_agent/workflows/llm/augmented_llm.py`: Defines memory, provider conversion, max iterations, tool filtering, and the repeated model/tool loop shape.

MineAgent keeps this shape but implements it in-process because Minecraft edits must return to the server thread.

`git-reference/github-mcp-server`:

- `pkg/inventory/server_tool.go`: Separates static tool definition from handler binding, with metadata and read-only hints.
- `pkg/inventory/builder.go`: Builds a filtered inventory of available tools and fails fast on unknown requested tools.
- `pkg/github/inventory.go`: Central inventory entry point that exposes all tools/resources/prompts.

MineAgent mirrors this by using static `AgentTool` definitions with JSON schemas plus delayed handler execution through `MineAgentToolRegistry`.

Official provider docs used for API shape:

- OpenAI function calling / Responses flow: https://developers.openai.com/api/docs/guides/function-calling
- OpenAI Responses API: https://platform.openai.com/docs/api-reference/responses
- Claude tool definition: https://platform.claude.com/docs/en/agents-and-tools/tool-use/define-tools
- Claude tool result handling: https://platform.claude.com/docs/en/agents-and-tools/tool-use/handle-tool-calls

## Code Map

Agent bridge:

- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentRuntime.java`
  - Owns the running session map, background HTTP executor, loop limit, cancellation, and server-thread tool dispatch.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/MineAgentToolRegistry.java`
  - Central MCP-shaped tool inventory: name, description, JSON schema, read-only flag, handler.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentHostToolRegistry.java`
  - Built-in host-only tool inventory. It currently exposes `mineagent_update_plan` for Codex-style visible progress tracking and deliberately stays out of external MCP `tools/list`.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentPlanStates.java`
  - Player-scoped visible plan snapshots for the native UI.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/OpenAiResponsesProvider.java`
  - OpenAI Responses API adapter.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/ClaudeMessagesProvider.java`
  - Claude Messages API adapter.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentConfigStore.java`
  - Player-scoped in-memory credentials plus environment fallback.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentRunLogger.java`
  - Records provider requests, provider responses, tool calls, tool results, and final/error states under the Minecraft run directory.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/command/MineAgentAgentCommands.java`
  - Player command surface for setup, config, start, status, and stop.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/web/MineAgentWebHost.java`
  - Local browser host UI for provider config, model selection, per-player/per-project project selection, new project creation, run control, continuation approval, sandbox-expansion approval, and global/project sandbox config.
- `mineagent-1.21.10/src/client/java/com/tico/mineagent/client/gui/MineAgentControlScreen.java`
  - Legacy non-pausing Minecraft UI retained for compatibility. `//mineagent web` starts the browser UI; `//mineagent` starts MCP.
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentModelCatalog.java`
  - Shared native/Web UI model-list refresh for OpenAI and Anthropic, with conservative fallback models and categorized failure messages.

Existing services reused:

- `mineagent-1.21.10/src/main/java/com/tico/mineagent/sandbox/SandboxSession.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/sandbox/SandboxSessions.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/geometry/GeometryEditService.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/geometry/GeometryParameterParser.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/edit/AgentEditService.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/mask/AgentMaskResolver.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/clipboard/AgentClipboard.java`

## Tool Loop

```mermaid
flowchart TD
    A["//mineagent agent start <task>"] --> B["Resolve provider config"]
    B --> C["Require complete sandbox"]
    C --> D["Model chooses explicit captures when needed"]
    D --> E["Create provider conversation"]
    E --> F["Send model request with prompt, images, and MineAgent tool schemas"]
    F --> G{"Model output"}
    G -->|final text| H["Send final chat message"]
    G -->|tool calls| I["Validate batch policy"]
    I --> J["Execute each permitted tool sequentially"]
    J --> K["Return JSON tool_result / function_call_output plus capture images"]
    K --> F
```

Important constraints:

- HTTP/model work runs on MineAgent background threads.
- Any block read/write or sandbox mutation is scheduled onto the Minecraft server thread with `MinecraftServer.execute`.
- Tool calls may arrive as a batch, but MineAgent still executes them sequentially in model order.
- The hard batch policy allows at most 16 counted operations and 16 read-only non-capture query calls. Counted operations are world/block edit tools plus copy, undo, and redo. Mask/anchor setup calls do not count toward the cadence, but the model still receives and must respect their success/failure results. After every group of 1-4 counted operations, the model must append one capture call before more counted operations or batch end.
- Capture tools that satisfy the hard review rule are `mineagent_raycast_capture`, `mineagent_virtual_camera_capture`, `mineagent_orthographic_capture`, `mineagent_depth_capture`, and `mineagent_section_capture`.
- Ordinary GPU color captures use the existing offscreen flow: MineAgent visualization overlays and vanilla targeting outlines are suppressed, temporary night-vision normalization is applied for the capture, and previous client state is restored afterward.
- After a successful world-changing tool, the runtime marks the client view as potentially stale. The next read-only query or capture in the same batch first sends a client sync-barrier request; the client waits a short number of client ticks, then ACKs. Captures only run after that ACK, so screenshots should not race ahead of block update packets or chunk mesh rebuilds.
- Tool output `warnings` are reserved for actionable issues. Non-actionable capture facts are returned under `notes` so model logs are not flooded with repeated backend descriptions.
- `mineagent_update_plan` is a built-in host-state tool. It updates the native UI progress panel, is not an external MCP primitive, is not a counted operation, and does not satisfy the capture cadence.
- Batch policy violations reject non-query calls before edits execute. If a non-query call fails during execution, later non-query calls in that batch are skipped while query calls may still run.
- Editing tools enforce the active sandbox in bounded modes through `GeometryEditService` or `AgentEditService`. Explicit full permission disables spatial edit boundaries; world bounds, masks, history and work budgets remain.
- `mineagent_python_execute` computes a bounded plan in a fresh CPython worker after a registered `mineagent_python_snapshot` read. The wrapper is exclusive within its outer batch; expanded registered operations execute sequentially with automatic synchronized captures after every 1–4 operations. Each edit keeps its own history record. See [mcp-python-api.md](mcp-python-api.md).
- `SandboxSessions.sync(player)` runs after each tool so the client visualization stays current.
- Startup does not wait for a fixed capture set. Agent-requested image attachments still need server-readable PNG files, so the current transport is best suited to local/integrated-client workflows.

## Current Tools

Built-in host-only:

- `mineagent_update_plan`
  - Updates the visible progress plan shown in the MineAgent UI.
  - The input is the full current plan, not a patch.
  - Steps use `pending`, `in_progress`, or `completed`, with at most one `in_progress` step.
  - This follows the Codex pattern of keeping visible planning as host-side state rather than a domain MCP tool.

Read-only:

- `mineagent_get_sandbox`
  - Returns sandbox completeness, min/max bounds, player block position, dimension, selector, anchors, reusable masks, and clipboard summary.

Client perception:

- `mineagent_raycast_capture`
  - Captures the current client camera view as four aligned image channels: textured color, depth, block-id color map, and XYZ block-position map.
  - This is a client perception tool, not a world edit. It should default to `mode: "sandbox"` so the model sees only the approved workspace. `mode: "free"` is reserved for deliberate player-approved context checks outside the sandbox.
  - The in-game test path currently exists as `//mineagent raycast`, `//mineagent raycast free`, `//mineagent raycast <fov_degrees>`, and `//mineagent raycast <fov_degrees> free`.
  - The tool returns structured metadata, displays the generated images in the MineAgent UI, saves PNGs locally, and attaches those PNGs to the next provider request when the selected provider/model accepts image input.
- `mineagent_virtual_camera_capture`
  - Requires explicit `x`, `y`, `z`, `yaw_degrees`, `pitch_degrees`, `width`, `height`, and `fov_degrees`.
- `mineagent_orthographic_capture`
  - Requires `target`, `yaw_degrees`, `pitch_degrees`, `view_height`, `width`, `height`; no sandbox framing or fixed view count.
- `mineagent_depth_capture`
  - Same parallel camera, with aligned GPU depth PNG/PFM/calibration. Existing virtual/parallel tools also accept `include_depth`, `depth_near`, `depth_far`.
- `mineagent_section_capture`
  - Same parallel camera plus a bounded read region and independent cutting plane. Fabric model tessellation, clipping and caps use private resources; no world/player-mesh edits. Optional depth; omitted rendering and cap limits are reported.
  - See [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md) for GPU readback, resource lifetime and compatibility limits.
- `mineagent_block_palette_query`
  - Queries the bundled `minecraft_block_color_palette.csv` by color, block id, table column, or full-row text.
  - Intended for visual and geometric material selection: color harmony, face variation, shape family, support behavior, opacity/alpha coverage, and geometry details should drive block choice before a `minecraft:block_id` is selected.

Sandbox state:

- `mineagent_set_anchor`
  - Creates or replaces one or more named coordinate anchors for later `@anchor+dx,dy,dz` coordinates.
  - Preferred input is `anchors: [{"name": "...", "pos": "x,y,z"}, ...]`, so the agent can establish a small local coordinate frame in one tool call.
- `mineagent_mask_define`
  - Creates or replaces a named reusable mask. Supported modes include `all`, `none`, `existing`, `air`, `solid`, `blocks`, `not_blocks`, `any_of`, `all_of`, and `not`.
- `mineagent_mask_list`
  - Lists currently defined masks.
- `mineagent_mask_delete`
  - Deletes a named mask.

Geometry edits:

- `mineagent_set_block`
  - Sets one explicit block coordinate to one block state, hard-clipped to the sandbox.
- `mineagent_python_execute`
- `mineagent_python_snapshot`
  - Structured WorldEdit `//gen` equivalent for agents. The agent provides explicit bbox corners and an expression string instead of relying on a selection or Minecraft chat parsing.
  - Supports arithmetic, statements, `if/else`, `return`, assignment and mutation, random/noise helpers, block queries, and legacy-style `type`/`data` output rewrite through modern block ids/blockstate ordinals.
  - Rejects loops, `switch`, `break`/`continue`, `megabuf`/`gmegabuf`, and `closest`/`gclosest`.
- `mineagent_box_corners`
- `mineagent_box_origin`
- `mineagent_ellipsoid_center`
- `mineagent_ellipsoid_box`
- `mineagent_cylinder`
- `mineagent_line`
- `mineagent_curve`

WorldEdit-style region edits:

- `mineagent_replace`
  - Replaces block states in a coordinate box. It accepts `from_blocks`, a named source mask, or both combined with logical AND.
- `mineagent_move`
  - Snapshots an inclusive source box, clears source positions that pass the source mask, and overwrites target positions by the vector `to_reference - from_reference`. `ignore_air` is the WorldEdit `-a` behavior.
- `mineagent_copy`
  - Copies an inclusive source box into a player-session clipboard relative to a reference point, optionally filtered by a source mask.
- `mineagent_paste`
  - Pastes the session clipboard at a reference point. Its optional mask is evaluated against target positions that may be overwritten, not against clipboard source entries.
- `mineagent_stack`
  - Repeats an inclusive source box along one strict axis direction. `source_mask` controls which source blocks are copied; `target_mask` controls which target positions may be overwritten.

Block arguments use Minecraft block-state syntax through `BlockStateArgument`, so the tool path reuses the same parser as the manual command path instead of inventing a separate block-id parser.

## Provider Adapters

OpenAI Responses:

- Sends OpenAI hosted `web_search` plus MineAgent function tools with JSON schema parameters.
- Uses `tool_choice: "auto"` so the model can decide when to search or call MineAgent tools.
- Allows provider-side parallel tool-call output, but MineAgent serializes execution and enforces its own batch policy.
- Sends initial and subsequent MineAgent capture images as Responses `input_image` content using base64 data URLs.
- Requests `web_search_call.action.sources` in `include`, so the run log can capture searched sources returned by OpenAI.
- The in-game model selector can refresh available OpenAI model ids with `GET https://api.openai.com/v1/models`; if refresh fails, it falls back to bundled defaults and shows a clearer error category.
- Parses `output` items with `type == "function_call"`.
- Sends tool results back as `function_call_output` items with the returned `call_id`.
- Uses `previous_response_id` to keep provider-side state across iterations and resends the MineAgent system prompt each request. The latest id is saved per player/project in `conversation_state.json`, but it is restored only when the player explicitly chooses Continue for a selected project. Normal Start creates a fresh provider conversation.
- Failure messages are categorized for common cases such as local network/offline, API key/auth rejection, quota/billing, rate limit, invalid request, and provider-side failures.

Claude Messages:

- Sends Anthropic hosted `web_search_20250305` plus MineAgent tools with `name`, `description`, and `input_schema`.
- Sends initial and subsequent MineAgent capture images as Messages `image` content with base64 PNG sources.
- Compacts local Claude message history into the active project's `conversation_state.json` without image payloads or large raw tool outputs. The compacted state is restored only when the player explicitly chooses Continue for a selected project.
- Anthropic web search requires supported Claude models and Console-side enablement; search failures may be returned inside a successful 200 response as `web_search_tool_result_error`.
- The in-game model selector can refresh available Claude model ids with `GET https://api.anthropic.com/v1/models` using `anthropic-version: 2023-06-01`; if refresh fails, it falls back to bundled defaults and shows a clearer error category.
- Parses `content` blocks with `type == "tool_use"`.
- Appends assistant tool-use blocks to history, then immediately appends user `tool_result` blocks before the next request, matching Claude's ordering requirement.
- Uses `is_error: true` when a MineAgent tool fails.
- Failure messages are categorized for common cases such as local network/offline, API key/auth rejection, quota/billing, rate limit, invalid request, and provider-side failures.

## Native UI And Observability

Current host UI behavior (native preview controls remain available in the legacy screen):

- `//mineagent web` starts the browser UI; `//mineagent` starts MCP. The legacy in-game control screen remains non-pausing when opened through its compatibility path.
- Provider, model, and API key can be configured in the screen. The model field is a provider-aware dropdown with an online refresh button.
- Agent activity is mirrored into chat with short statuses such as `thinking` and tool names, and into the UI with expandable details.
- The right panel includes a `Progress` section driven by the built-in host-only plan tool. This gives long building runs a visible checkpoint list without changing the external MCP tool inventory.
- Tool calls and results are retained in the UI log so the player can inspect what the model attempted.
- The Web UI treats selecting an existing project as the project-resume path and creating a new project as a fresh path. Fresh starts do not load provider state. Existing-project starts load `conversation_state.json`; if provider state cannot be resumed, MineAgent instructs the model to re-read project design docs and rely on fresh screenshots.
- Yellow edit-bound boxes accumulate for every successful affected operation in the current counted-operation batch. They clear at the start of the next counted-operation batch or when the run ends/stops.
- Raycast captures are displayed as scaled previews. Large captures keep their real resolution internally but are fit into the UI preview area.
- GPU captures are displayed as scaled previews. They are rendered without MineAgent sandbox/edit-bound overlays, with temporary night-vision normalization, and with explicit projection/framing for parallel captures. Optional depth and private-mesh sections have the separate channel semantics described above.
- Raycast and GPU capture images are written as PNGs under `run/mineagent-logs/captures/` with a `captures.jsonl` index for audit/replay.
- Agent-requested capture PNGs are also attached to the next provider request. Provider request logs redact base64 image bodies while keeping local image paths in tool results.
- The loop requests player approval every 64 tool calls before continuing.

Backend observability:

- `AgentRunLogger` writes provider requests, provider responses, tool calls, tool results, and final/error states into the run directory.
- Client capture code writes rendered/raycast images into `mineagent-logs/captures/`; the server-side tool result includes a short saved-file summary so the backend run log can show that images were archived.
- These logs are intended for debugging and audit. They are not player-facing and should be treated as sensitive because prompts, tool arguments, and provider outputs can reveal private build intent or API-related failure details.

## MCP Direction

MineAgent now has both an in-mod built-in host path and a local external MCP endpoint:

- Built-in host: OpenAI/Claude provider loop inside the mod. It uses `mineagent_update_plan` plus the stable MineAgent MCP tool registry.
- External host: Codex, Claude, or another MCP-capable client can connect to the local HTTP JSON-RPC endpoint started by `//mineagent agent mcp start`.

The shared registry still follows the same principles:

- Static tool metadata.
- JSON schemas.
- Read-only/write distinction.
- Central tool routing by name.
- Handler execution separated from provider adapters.

The external endpoint intentionally exposes only domain tools/resources. Built-in host planning remains host-side state, matching Codex's separation between its own progress UI and connected MCP servers.

## Safety Notes

- All MineAgent commands still inherit the root `source.hasPermission(2)` requirement.
- API keys typed through commands are memory-only but may appear in Minecraft/server logs.
- Tool loop pauses every 64 tool calls and asks the player before continuing, so it can continue indefinitely only with explicit player approval.
- The model can batch calls, but required captures force design review after every 1-4 counted operations. This is enforced by runtime validation, not just prompt wording.
- Undo/redo are one edit record per model-facing tool call. Batches are not treated as atomic history units.
- Single-edit candidate block-count approval limits have been removed for sandboxed edits; write paths still hard-clip to the sandbox and report skipped/clipped counts.
- Edit tools return `changed`, `unchanged`, `skipped_outside_sandbox`, `skipped_outside_world`, `skipped_by_mask`, warnings, affected bounds, and clipped status so the model can correct itself.
- Do not add a direct world-editing provider shortcut. Provider adapters should only return tool calls; actual Minecraft edits belong in registry handlers and existing geometry services.

## Raycast Perception MCP Contract

MCP tool name: `mineagent_raycast_capture`.

Recommended model behavior:

- Prefer `mode: "sandbox"` for design, inspection, and verification tasks.
- Use `mode: "free"` only when the player explicitly asks for broader context outside the sandbox.
- Start with `resolution: 128` for fast checks or `256` for planning. Use `512` only when texture detail matters because CPU raycast cost scales with pixel count.

Input schema draft:

```json
{
  "mode": "sandbox",
  "resolution": 256,
  "fov_degrees": 75
}
```

Allowed `resolution` values for the agent tool: `128`, `256`, `512`.

Allowed `fov_degrees` values for the agent tool: `45`, `60`, `75`, `90`.

Output schema draft:

```json
{
  "mode": "sandbox",
  "resolution": 256,
  "fov_degrees": 75,
  "duration_ms": 123,
  "camera": { "x": 0.0, "y": 64.0, "z": 0.0 },
  "pixels": {
    "hit": 42131,
    "air": 18840,
    "out_of_sandbox": 4565
  },
  "channels": {
    "color": "shown in UI, saved locally, attached to next provider request when supported",
    "depth": "shown in UI, saved locally, attached to next provider request when supported",
    "block_id": "shown in UI, saved locally, attached to next provider request when supported",
    "position": "shown in UI, saved locally, attached to next provider request when supported"
  },
  "model_image_pixels_available": true,
  "images_available_in_ui": true,
  "saved_image_count": 4
}
```

Channel semantics:

- `color`: client-side CPU raycast color. Blocks use client baked-model quad texture sampling from the active resource pack where possible. Fluids currently use biome/map-color fallback. Entities are intentionally skipped.
- `depth`: grayscale inverse distance, brighter is nearer.
- `block_id`: deterministic color hash of the hit block id. `air` and `out_of_sandbox` must use distinct reserved colors.
- `position`: hit block XYZ normalized to RGB across the visible hit bounds. `air` and `out_of_sandbox` must use distinct reserved colors.

Sandbox semantics:

- `sandbox` mode clips each ray to the current MineAgent sandbox AABB before traversal. A pixel is `out_of_sandbox` when the ray never intersects the sandbox.
- A pixel is `air` when the ray intersects the sandbox but finds no block/fluid hit inside it.
- `free` mode traces from the current client camera without sandbox clipping, so misses are `air` rather than `out_of_sandbox`.

Implementation notes:

- The current implementation performs one world ray traversal per pixel and derives all four channels from that one sample.
- It uses shared chunk caching, empty-section checks, optional sandbox chunk preloading for moderate sandbox sizes, and tile-level CPU parallelism.
- It does not render entities, block entities, shader effects, Iris/Sodium-specific renderers, connected textures, or other custom GPU renderer output.
