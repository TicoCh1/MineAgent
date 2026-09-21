# Blockbench MCP And MineAgent Comparison Report

> Historical analysis. The 2026-09-07 camera/full-access changes supersede earlier startup-eight-view and sandbox-camera descriptions below. Current behavior and validation: [current-implementation-status.md](current-implementation-status.md), [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md).

This document records the analysis of `git-reference/blockbench-mcp-plugin` and compares its MCP architecture, editing model, and multimodal inspection loop with the current MineAgent implementation.

The goal is not to copy Blockbench MCP wholesale. The useful lesson is narrower: Blockbench MCP has a mature MCP packaging pattern, while MineAgent has a much stricter Minecraft-world safety and perception problem.

## Source Scope

Blockbench MCP reference:

- `git-reference/blockbench-mcp-plugin/README.md`
- `git-reference/blockbench-mcp-plugin/package.json`
- `git-reference/blockbench-mcp-plugin/LICENSE`
- `git-reference/blockbench-mcp-plugin/CLAUDE.md`
- `git-reference/blockbench-mcp-plugin/index.ts`
- `git-reference/blockbench-mcp-plugin/lib/factories.ts`
- `git-reference/blockbench-mcp-plugin/lib/util.ts`
- `git-reference/blockbench-mcp-plugin/lib/sessions.ts`
- `git-reference/blockbench-mcp-plugin/server/server.ts`
- `git-reference/blockbench-mcp-plugin/server/net.ts`
- `git-reference/blockbench-mcp-plugin/server/tools.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/camera.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/ui.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/cubes.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/mesh.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/project.ts`
- `git-reference/blockbench-mcp-plugin/server/tools/element.ts`
- `git-reference/blockbench-mcp-plugin/server/resources.ts`
- `git-reference/blockbench-mcp-plugin/server/resources/validator.ts`
- `git-reference/blockbench-mcp-plugin/server/prompts.ts`
- `git-reference/blockbench-mcp-plugin/prompts/*.md`

MineAgent comparison references:

- `docs/agent-tool-loop-mcp-architecture.md`
- `docs/mcp-tool-inventory.md`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/MineAgentToolRegistry.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentRuntime.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentSystemPrompt.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/OpenAiResponsesProvider.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/ClaudeMessagesProvider.java`

## License And Reuse Boundary

`blockbench-mcp-plugin` is licensed as `GPL-3.0-only`.

MineAgent has been aligned to GPL-3.0, so architectural reference and direct adaptation are license-compatible in principle. If code is copied or closely ported, keep attribution and source references precise. This is especially relevant for:

- MCP factory/registry patterns.
- MCP image content formatting.
- Resource/prompt registration patterns.
- Session transport design.

Even though license compatibility exists, several Blockbench MCP capabilities should not be copied directly into MineAgent because they have a different safety model. The biggest examples are `risky_eval`, UI click emulation, and broad editor action triggering.

## Executive Summary

Blockbench MCP is best understood as a local MCP bridge into a single-user 3D model editor. It exposes object-model editing tools, UI automation tools, screenshots, resources, prompts, and an HTTP Streamable MCP endpoint.

MineAgent is a Minecraft world-editing agent. Its problem is not just exposing tools. It must also protect a sandbox boundary, serialize server-thread edits, handle client/server render delay, log every step, support undo/redo snapshots, survive other world changes, and force visual review because LLMs have weak 3D spatial self-checking.

The short comparison:

| Area | Blockbench MCP | MineAgent |
| --- | --- | --- |
| Runtime context | Desktop Blockbench editor | Fabric Minecraft client/server process |
| Edited object | Blockbench project object model | Real Minecraft world blocks |
| MCP style | Actual MCP server with SDK transport | Local MCP-style HTTP JSON-RPC endpoint plus an in-mod built-in host loop |
| Schema style | Zod schemas + factory registration | Hand-built Java JSON schemas |
| Visual feedback | Some tools return MCP image content directly; screenshot tools exist | Capture tools are separate; images saved locally, shown in UI, and attached to next provider request |
| Inspection cadence | Mostly soft, prompt/tool-design driven | Runtime-enforced capture after every 1-4 counted operations |
| Undo | Blockbench `Undo.initEdit` / `Undo.finishEdit` | MineAgent edit records with before/after block snapshots |
| Safety model | Trusted local editor automation | Hard sandbox, permission-gated commands, clipped edits, audit logs |
| Dangerous escape hatch | `risky_eval`, UI clicks, action trigger | Intentionally absent for model-facing world editing |

The most important conclusion:

> Blockbench MCP is a good reference for MCP engineering structure. It is not a good reference for MineAgent's world-edit safety boundary.

## Blockbench MCP Architecture

### Tool Factory

Blockbench MCP centralizes tool definition in `lib/factories.ts`.

Each tool has:

- `name`
- `description`
- annotations such as `title`, `destructiveHint`, `readOnlyHint`, and `openWorldHint`
- a Zod parameter schema
- a status marker
- an async `execute` function

`createTool()` stores a tool definition, registers it with the official MCP SDK, normalizes string results into MCP text content, and passes through already structured MCP content arrays.

This is stronger than MineAgent's current Java-side manual schema construction because the same metadata source supports:

- runtime tool registration
- UI/tool listing
- generated docs
- validation
- read-only/destructive hints

MineAgent currently has the right conceptual center in `MineAgentToolRegistry`, but its schemas are hand-authored JSON objects. That increases the risk that tool docs, provider schemas, system prompt wording, and UI display drift apart.

### MCP Transport

Blockbench MCP creates a local TCP/HTTP server in `server/net.ts`, using the MCP SDK's `WebStandardStreamableHTTPServerTransport`.

Important behavior:

- endpoint defaults to `/bb-mcp`
- health endpoints exist at `/health` and `/ready`
- sessions are keyed by `mcp-session-id`
- invalid or expired sessions are rejected
- per-session MCP servers are rebuilt by re-registering tools/resources/prompts
- TCP keep-alive and inactivity timeout are handled through `SessionManager`

This is a mature external-MCP shape. However, MineAgent should not expose a world-editing MCP endpoint without additional protections:

- bind to localhost only
- require a player-created session token
- require an active op/cheat-authorized player session
- require a complete sandbox before any write tool is listed or callable
- route every call through `MineAgentToolRegistry` and server-thread dispatch
- preserve audit logging

### Resources

Blockbench MCP exposes MCP resources:

- `projects://{id}`
- `nodes://{id}`
- `textures://{id}`
- validator resources such as status/checks/warnings/errors

This is a strong design pattern. Resources are a natural place for state that a model may need to query repeatedly but that is not really an action.

MineAgent should eventually expose similar read-only resources:

- current sandbox bounds and dimension
- anchors
- masks
- clipboard summary
- recent edit history
- recent warnings
- capture index
- block palette metadata
- provider/model capabilities

MineAgent now exposes the first resource set for external hosts: `sandbox://current`, `anchors://list`, `masks://list`, `history://recent`, `captures://index`, and `palette://metadata`. The remaining opportunity is to keep expanding these as small state windows rather than large prompt blobs.

### Prompts

Blockbench MCP includes prompt resources and strategy prompts, such as:

- UI-driven model creation
- programmatic model creation
- import-based model creation
- geometry file creation
- Blockbench native API notes
- eval safety notes

This modularity is useful. MineAgent's system prompt is currently a large Java text block. It should eventually be split into composable fragments:

- core identity and safety
- sandbox and coordinate rules
- material/aesthetic rules
- batch/capture rules
- tool-selection rules
- provider-search behavior
- failure/reporting behavior

This does not mean MineAgent must expose all of those as MCP prompts immediately. But the source should become modular enough that docs, provider prompts, and future MCP prompts stay synchronized.

## Blockbench MCP Editing Model

Blockbench MCP exposes three broad classes of editing tools.

### Structured Object Editing

Examples:

- `place_cube`
- `modify_cube`
- mesh creation/editing tools such as sphere, cylinder, extrude, subdivide, knife, move vertices, merge vertices, and face creation
- texture and UV tools
- group/outline tools

These tools are similar in spirit to MineAgent geometry tools: they accept structured parameters and edit a controlled domain model.

The key difference is the target:

- Blockbench edits a project model tree.
- MineAgent edits world blocks inside a mutable Minecraft world.

Blockbench can directly instantiate `Cube`, `Mesh`, `MeshFace`, update geometry, and call `Canvas.updateAll()`. MineAgent must parse Minecraft block states, clip to the sandbox, schedule server-thread writes, track skipped blocks, wait for client render settlement before perception, and save undo snapshots.

### UI And Action Automation

Blockbench MCP exposes tools such as:

- `trigger_action`
- `emulate_clicks`
- `fill_dialog`

These operate closer to the editor UI layer. `trigger_action` can call Blockbench actions from `BarItems`; `emulate_clicks` dispatches mouse events; `fill_dialog` manipulates Blockbench dialog state.

This is useful for Blockbench because some editor features may only exist as UI actions. It is dangerous for MineAgent because UI action emulation would bypass the carefully defined world-edit API.

MineAgent should prefer direct API tools, not simulated player clicks or arbitrary command text.

### Risky Eval

Blockbench MCP includes `risky_eval`, which evaluates JavaScript in the Blockbench context.

Its schema rejects a few patterns such as `console.`, `//`, and `/* */`, but this is not a strong security boundary. It remains an arbitrary code execution capability in the editor context.

This can be useful for a trusted local Blockbench workflow because it lets a capable model inspect and call native APIs that have no formal MCP tool yet.

MineAgent should not expose an equivalent model-facing world-edit eval. It would conflict with the central project rule:

> Provider adapters must not edit the world directly. They may only ask for registered MineAgent tools; all reads and writes must pass through the tool registry and server-thread execution path.

If MineAgent ever adds eval-like functionality, it should be:

- dev-only
- disabled by default
- not listed to normal agent runs
- not able to bypass sandbox checks
- never allowed as a provider-facing general tool

## Blockbench MCP Multimodal Inspection

Blockbench MCP has several image-producing paths.

### `capture_screenshot`

`capture_screenshot` returns image data from the current Blockbench 3D preview.

Implementation:

- select or resolve the project
- get `Preview.selected`
- run `Canvas.withoutGizmos(...)`
- call `preview.render()`
- call `preview.canvas.toDataURL()`
- convert the image to MCP image content

This is a clean and appropriate implementation for Blockbench because the editor already has a stable 3D preview canvas.

### `capture_app_screenshot`

`capture_app_screenshot` captures the entire Blockbench app window.

Implementation:

- uses `Screencam.fullScreen`
- relies on Electron capture behavior
- wraps the callback with a timeout
- returns MCP image content

This is useful for UI automation debugging, because the model can see dialogs, panels, and app state.

MineAgent does not have an equivalent need in the normal agent loop. The model should not be driving the MineAgent UI. The player is driving the UI, and the model is driving tools.

### Operation-Integrated Screenshots

Some Blockbench tools return a screenshot as part of the operation result. Important examples:

- `trigger_action` attempts to return an app screenshot after triggering an action
- `emulate_clicks` returns an app screenshot after dispatching click events
- `set_camera_angle` returns a preview screenshot after changing the view
- import/camera-related workflows can return visual feedback

However, not every editing operation returns an image. Ordinary structured editing tools such as `place_cube` and `modify_cube` generally return text/IDs rather than screenshots.

Therefore the correct interpretation is:

> Blockbench MCP makes visual feedback easy and sometimes operation-integrated, but it does not enforce that every edit returns an image.

## MineAgent Multimodal Inspection

MineAgent separates editing tools from capture tools.

Current perception tools:

- `mineagent_raycast_capture`
- `mineagent_virtual_camera_capture`
- `mineagent_sandbox_isometric_capture`

Current image behavior:

- images are displayed in the MineAgent UI
- images are saved under the Minecraft run directory in `mineagent-logs/captures/`
- `captures.jsonl` records an index
- agent-requested images are attached to the next provider request if the provider/model supports image input
- provider request logs redact base64 image bodies while preserving local paths

This is different from Blockbench MCP, where image content can be returned directly inside a `call_tool` result.

MineAgent's separation is deliberate. Minecraft world rendering has more latency and state complexity than Blockbench preview rendering:

- server-thread block writes
- client packet sync
- chunk mesh rebuild
- lighting/render effects
- third-party render mods
- shader effects
- sandbox overlays/edit bounds that must be hidden during capture
- time-of-day lighting differences

Because of that, MineAgent has a client world/render sync barrier after edits before later read-only queries or captures in the same batch.

## The Check/Edit Coupling Difference

This was the central question in the follow-up discussion.

The accurate distinction is:

> MineAgent makes inspection a separate tool call, then enforces inspection cadence at runtime. Blockbench MCP provides dedicated screenshot tools and sometimes returns screenshots from specific operations, but it does not have MineAgent's hard "every 1-4 counted operations must be followed by a capture" rule.

MineAgent shape:

```text
model plans batch
-> counted edit operation(s), max 1-4 before capture
-> required capture tool
-> runtime validates the pattern before executing edits
-> after capture result, model must self-review before continuing
```

Blockbench MCP shape:

```text
model edits model
-> tool updates Blockbench project/canvas
-> some tools return screenshot immediately, others return text/ids
-> model may call capture_screenshot or capture_app_screenshot when it decides to inspect
```

Blockbench MCP has no equivalent runtime rule:

- no hard "every N edits must inspect"
- no batch-level rejection if the model forgets to inspect
- no required self-review cadence
- no distinction between counted operations and query/capture calls

This is acceptable for Blockbench because the scene is usually smaller, local, and object-model based.

For MineAgent, the hard rule is justified because:

- LLM 3D spatial consistency is weak
- Minecraft edits can create large mistakes quickly
- screenshots can be stale without synchronization
- material/lighting/silhouette problems are hard to catch from JSON counts
- the player needs auditability
- undo exists but should not be the main safety mechanism

## Batch Policy Comparison

MineAgent currently has a stricter loop:

- at most 16 counted operations per batch
- at most 16 read-only non-capture query calls per batch
- after every group of 1-4 counted operations, one capture is required
- capture tools are not counted as query calls
- setup calls such as anchors and masks do not count toward the operation cadence, but their success/failure must be checked
- if a non-query call fails, later non-query calls are skipped
- query calls may still run after a failure
- undo/redo remain one edit record at a time

Blockbench MCP does not implement a comparable runtime-level policy.

It has useful soft patterns:

- some operation tools return screenshots
- screenshot tools are easy to call
- prompts encourage appropriate workflows
- tool annotations distinguish destructive/read-only/open-world actions

But these are not enforcement. They rely on the model's behavior and the MCP client workflow.

MineAgent should keep runtime enforcement.

## What MineAgent Should Learn From Blockbench MCP

### 1. Single Source Of Truth For Tools

MineAgent should evolve from hand-built JSON schema helpers toward a richer tool metadata layer.

A MineAgent tool spec should probably include:

- name
- title
- description
- category
- JSON schema
- result schema or result field contract
- read-only flag
- destructive flag
- counted-operation flag
- capture-tool flag
- setup-tool flag
- sandbox-required flag
- provider/image requirements
- UI status text
- docs text

Then this metadata should generate or feed:

- provider tool schemas
- MCP docs
- UI tool display
- system prompt fragments
- runtime batch validation
- external MCP adapter registration

Blockbench MCP's `ToolSpec` is a good reference for this, even though MineAgent's implementation would be Java rather than TypeScript/Zod.

### 2. MCP Image Content For External MCP

If MineAgent later exposes an actual MCP server, capture tools should return MCP image content directly, not only JSON paths.

Recommended future shape:

- structured metadata in `structuredContent`
- one or more MCP image content items
- local saved path in metadata
- log index id
- notes/warnings separated

This would preserve MineAgent's audit model while matching MCP-native multimodal expectations.

### 3. Resources For Persistent State

MineAgent should move repeated read-only state into resource-like surfaces:

- sandbox
- anchors
- masks
- clipboard summary
- recent edits
- recent captures
- palette documentation
- provider capabilities
- warning/error history

This would reduce pressure on the model to call ad-hoc tools just to reconstruct stable context.

### 4. Actionable Lookup Errors

Blockbench helper functions return errors such as "use list_outline" or "use list_textures" when an element cannot be found.

MineAgent should continue and strengthen this pattern:

- missing mask should suggest `mineagent_mask_list`
- bad anchor should suggest current anchors from `mineagent_get_sandbox`
- bad palette query should suggest valid modes and useful examples
- clipped edit should identify sandbox min/max and affected requested bounds

### 5. Modular Prompting

Blockbench MCP's prompt fragments are easier to maintain than one long prompt.

MineAgent should eventually compose the system prompt from source fragments:

- project identity
- safety
- coordinates
- materials
- web search/reference behavior
- batch policy
- perception/capture usage
- undo/redo
- error reporting

The output can still be one provider system prompt. The important improvement is source maintainability.

## What MineAgent Should Not Copy

### `risky_eval`

This is the clearest no.

An eval tool would let the model bypass:

- sandbox clipping
- server-thread scheduling
- undo snapshots
- logging contracts
- mask semantics
- permission intent
- WorldEdit-derived safety rules

It conflicts with MineAgent's core design.

### UI Click Automation

Blockbench can emulate editor clicks because the model is operating a desktop editor.

MineAgent should not have the model emulate the player's UI. The model should call explicit tools. Player UI should remain player-facing.

### Broad Action Triggering

Blockbench can trigger registered editor actions. A Minecraft equivalent would be model-triggered commands or arbitrary game actions, which would be too broad.

MineAgent should expose explicit, reviewed tools only.

### Soft-Only Visual Review

Blockbench's visual review is mostly opt-in. MineAgent should not weaken its hard capture cadence. The capture cadence is one of MineAgent's most important safeguards against spatial drift.

## Current MineAgent Advantages Over Blockbench MCP

MineAgent is already stronger in several areas that matter for Minecraft:

- hard sandbox boundary
- required capture cadence
- initial eight sandbox isometric views
- undo/redo based on world snapshots
- local capture archive and JSONL index
- provider request/response/tool logs
- separation of warnings and notes
- explicit clipping/skipped counts
- source and target masks for destructive edits
- anchors with explicit coordinate syntax
- rejection of player-relative `~`
- client world/render sync barrier after edits
- yellow edit-bound visualization by batch

These should be preserved.

## Current MineAgent Weaknesses Revealed By The Comparison

### Manual Schema Drift Risk

MineAgent's Java JSON schema helpers are workable, but as the tool count grows they become risky. A future refactor should make tool metadata more declarative and generate docs from it.

### MCP-Native Boundary

MineAgent now has a local MCP-style HTTP JSON-RPC endpoint. External hosts use the shared `MineAgentMcpRegistry`, while the built-in OpenAI/Claude loop can add host-only tools such as `mineagent_update_plan` without changing external `tools/list`.

The important boundary remains the same: external transport wraps the existing registry rather than creating a second tool path.

### Capture Result Semantics Are Provider-Specific

MineAgent attaches images to the next OpenAI/Claude request. This works for the current providers, but true MCP clients expect image content in the tool result itself.

External MCP tool results now include image content when saved capture files are available. Built-in provider flows still attach captures to the next model request for OpenAI/Claude.

### Prompt Maintainability

`AgentSystemPrompt` is now doing a lot. It should be modularized before the next major tool expansion.

### UI/Backend Result Separation Needs Discipline

The earlier crash around overly large UI status strings shows that tool results for models and concise client status messages should remain separate.

Blockbench avoids some of this by returning MCP content directly to the MCP client. MineAgent has more surfaces:

- model result
- player chat
- MineAgent UI activity log
- backend audit log
- capture index

Each needs a different verbosity level.

## Recommended MineAgent Follow-Up Design

### Priority 1: Tool Metadata Layer

Add a richer metadata model around `AgentTool`:

```text
AgentToolSpec
  name
  title
  category
  description
  inputSchema
  resultSummarySchema
  readOnly
  destructive
  countedOperation
  captureTool
  setupTool
  sandboxRequired
  status
  uiSummaryTemplate
  docsSection
```

This would make batch validation less hardcoded and documentation more reliable.

### Priority 2: Generated Tool Docs

Generate or partially generate `docs/mcp-tool-inventory.md` from tool specs.

Manual docs can still include explanations and design notes, but the list of tool names, schemas, categories, and counted/capture/query status should come from code metadata.

### Priority 3: MCP-Native Capture Result Shape

For a future external MCP adapter, define capture result output like:

```json
{
  "content": [
    {"type": "text", "text": "sandbox_isometric capture completed"},
    {"type": "image", "mimeType": "image/png", "data": "..."}
  ],
  "structuredContent": {
    "capture_id": "...",
    "paths": ["..."],
    "width": 512,
    "height": 512,
    "mode": "sandbox_isometric",
    "elapsed_ms": 276,
    "warnings": [],
    "notes": []
  }
}
```

The in-mod provider path can continue using saved files and provider-specific image attachment, but the model-facing abstraction should be compatible with MCP content semantics.

### Priority 4: MineAgent Resources

Add a resource layer or resource-like read tools for:

- sandbox
- masks
- anchors
- palette help
- recent captures
- recent edit records
- warnings/errors

This will make external MCP integration cleaner and reduce query clutter.

### Priority 5: Keep Eval Out

Explicitly preserve the rule that MineAgent provider adapters and model-facing tools cannot bypass registered tool handlers.

Blockbench MCP's `risky_eval` is a useful contrast case, not a MineAgent target.

## Final Interpretation From The Discussion

The user's question was whether the difference can be summarized as:

> MineAgent's checking is a separate tool call, while Blockbench MCP's checking is naturally integrated into every operation return.

The corrected answer is:

> MineAgent's checking is a separate capture tool call, enforced by runtime cadence. Blockbench MCP's checking is partially integrated into some operation returns and also available as standalone screenshot tools, but it is not attached to every edit and not enforced every N operations.

The user also asked whether Blockbench MCP has a rule like MineAgent's "must inspect every four operations."

The answer is:

> No. Blockbench MCP has no comparable hard rule. It relies on tool design, screenshots being easy to call, and prompt/workflow expectations. MineAgent's inspection cadence is stricter and should remain stricter because Minecraft world editing has higher spatial, synchronization, and safety risk.

This difference is central and should guide future design:

- Blockbench MCP is "inspection is convenient."
- MineAgent is "inspection is mandatory."

## Implemented MineAgent Input-Context Optimization

The current MineAgent implementation now applies the Codex-style prompt-cache lesson more directly:

- `AgentSystemPrompt.TEXT` is a stable, sectioned instruction prefix. It avoids run-specific sandbox/player/session facts.
- `AgentPromptContext` builds a separate first-turn `<mineagent_context>` input containing provider/model, dimension, player position, sandbox bounds, session anchors/masks/clipboard/history, stable tool order, tool metadata, and initial capture labels.
- OpenAI and Claude providers now place that context before `<user_request>` in the initial user message, while continuing to send the same stable system prompt each provider request.
- `AgentToolMetadata` centralizes tool title/category/status/read-only/destructive/counted/capture/setup/sandbox/world-changing metadata without adding or removing tools.
- `MineAgentToolRegistry` now routes tool creation through a local `tool(...)` factory that validates metadata against the registered read-only flag.
- `AgentRuntime` uses metadata for batch classification and writes richer `tool_registry` and `prompt_context` JSONL events for auditing.

The next natural step is generated docs from the same metadata/schema source, similar to Blockbench MCP's docs manifest.
