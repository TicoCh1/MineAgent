# MineAgent Standard MCP Server Strategy

## Goal

MineAgent now uses a dual-host architecture:

- **Built-in host**: the existing in-mod OpenAI/Claude loop remains the default path for long autonomous building runs.
- **External host**: Codex, Claude, or another MCP-capable host can connect to MineAgent through a local standard MCP endpoint.

Both paths share the same stable MineAgent MCP registry layer. The built-in host consumes that registry internally; the external host consumes it over MCP JSON-RPC.

The built-in host may add host-side tools around the MCP registry. These are not MCP primitives. The current example is `mineagent_update_plan`, a Codex-style visible progress tool used only by the in-mod OpenAI/Claude loop.

## Transport And Lifecycle

MineAgent exposes a local Streamable HTTP-style JSON-RPC endpoint:

```text
http://127.0.0.1:39321/mcp
```

The port can be changed when starting the server:

```text
//mineagent agent mcp start 39322
```

Lifecycle support:

- `initialize`
- `notifications/initialized`
- `ping`
- `tools/list`
- `tools/call`
- `resources/list`
- `resources/templates/list`
- `resources/read`

The endpoint binds to `127.0.0.1` only. Starting it requires the normal MineAgent operator-level command permission because the MCP session targets the player who started it.

## Host Mode

Commands:

```text
//mineagent agent host internal
//mineagent agent host external
//mineagent agent host
//mineagent agent mcp start
//mineagent agent mcp status
//mineagent agent mcp stop
```

`internal` is the default. In `external` mode, `//mineagent agent start ...` is blocked so the user does not accidentally run the built-in provider loop while expecting Codex or Claude to drive the MCP server.

Starting `//mineagent agent mcp start` switches the current player to external host mode and prints the MCP URL.

## Registry Strategy

`MineAgentMcpRegistry` is the shared registry wrapper. It builds:

- the existing `MineAgentToolRegistry` tool list
- the MineAgent MCP resources list

Tool count and tool names stay stable. This is intentional for Codex-style prompt-cache friendliness and external-host strategy stability. Invalid operations should fail through tool results rather than causing tools to appear/disappear dynamically.

Built-in host-only tools are kept in `AgentHostToolRegistry` and prepended only to the internal provider loop. They do not appear in external `tools/list`, so adding UI/progress behavior for the built-in host does not destabilize external host schemas.

The external `tools/list` response includes MCP-friendly metadata:

- `name`
- `title`
- `description`
- `inputSchema`
- `annotations.readOnlyHint`
- `annotations.destructiveHint`
- `annotations.idempotentHint`
- `annotations.openWorldHint`

The block palette search capability remains a tool:

```text
mineagent_block_palette_query
```

This is still the preferred path for color/material lookup because it filters and ranks a small candidate set instead of asking the model to read a large table.

## Resources

MineAgent exposes small read-on-demand resources:

| URI | Purpose |
|---|---|
| `sandbox://current` | Current sandbox boundary, dimension, player position, clipboard summary, and history counts |
| `anchors://list` | Current named coordinate anchors |
| `masks://list` | Current reusable mask definitions |
| `history://recent` | Small recent undo/redo summary |
| `captures://index` | Recent saved capture metadata, without image bytes |
| `palette://metadata` | Small palette metadata and guidance |

`palette://metadata` intentionally does not expose the full CSV. It marks the full table as large and not recommended for routine model reads. The normal route is still `mineagent_block_palette_query`.

`resources/templates/list` currently returns an empty list. This keeps Codex/Claude-style clients from receiving a method-not-found error while leaving paged or parameterized resources for later.

## Built-In Host Behavior

The built-in host still performs the full MineAgent agent loop:

- Codex-style visible plan updates through `mineagent_update_plan`
- model-selected explicit camera captures; no automatic startup screenshot set
- stable system prompt plus run-specific context
- stable tool schema order
- sequential tool execution
- batch policy validation
- required capture cadence
- client render sync before observations after world edits
- UI continuation approval after long tool-loop segments

The built-in host now reads tools and resources from the same MCP registry layer used by the external endpoint, then layers host-only planning/status behavior around it.

## External Host Behavior

The external host calls tools through independent MCP `tools/call` requests. MineAgent still enforces core safety at the tool boundary:

- all write tools remain sandbox-clipped
- coordinates still reject unsupported relative syntax at parsing boundaries
- world edits still run on the Minecraft server thread
- client capture tools still route through the MineAgent client capture channel
- after an external edit, later observation/query calls wait for the client world/render sync barrier when possible

Current external-host limitations:

- `mineagent_update_plan` is not exposed to external hosts. Codex and other hosts should use their own native planning UI when available.
- The built-in host's required capture cadence is **not enforced** for external hosts yet.
- Neither built-in nor external hosts receive automatic startup images. External hosts choose explicit perspective/orthographic/depth/section captures; see [mcp-tool-inventory.md](mcp-tool-inventory.md).
- Batch-level rejection rules from the built-in loop are not applied across independent external `tools/call` requests.
- The active MCP target is the player who started `//mineagent agent mcp start`; if that player leaves, tool/resource calls fail until a player starts the endpoint again.

These limits are deliberate for the first standardization pass. They keep Codex/Claude compatibility simple while preserving MineAgent's hard sandbox boundary.
