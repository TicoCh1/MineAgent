# MineAgent Current Implementation Status

## Geometry modelling guidance update

The workspace-root [cold-context evaluation](../../docs/prompt-evaluation-2026-10-13/README.md) contains a baseline, five guidance strategies, two cold holdouts and an independent blind review. The shared `AgentModelingGuide` prioritizes native geometry/modules and numeric palette evidence in both the built-in prompt and external MCP initialization/read-only `modeling://workflow` resource. Tool descriptions reinforce the same workflow. The latest offline full build passed **1589 regression checks**. These trials validate proposed schemas, geometry preparation, palette queries and restricted Python expansion; they do not establish live rendered quality, voxel fitting or TPS gains. The Blender control could not connect.

## October 2026 audit update

See the workspace-root [project audit](../../docs/project-audit-2026-10-13.md), [server pipelines](../../docs/server-agent-pipelines.md), [scheduler audit](../../docs/async-edit-scheduler-audit.md) and [network audit](../../docs/network-and-multiplayer-audit-2026-10-13.md). These supersede older limitations below about synchronous bulk submission, single-target MCP, external capture policy and force-overwrite history. The audit build passed with 1572 regression checks on Java 21.0.11; the subsequent modelling-guidance build above passed 1589. No Minecraft/Fabric/Loom/wrapper version was changed.

Registered bulk jobs commit across ticks with a shared 4 ms / 2048-step yield budget. Two UUID-routed credential pipelines, OP2/3/4 capabilities, dimension-specific sandbox/clipboard/history, owner-validated PNG uploads, authenticated per-player MCP, conflicting-history skips and aggregate retention limits are implemented. World commits remain sequential on the server thread. The Web listener remains single-owner, and real-world TPS/multi-client validation remains pending.

Updated: 2026-09-07

This is the high-level progress ledger for the current MineAgent implementation. It is intentionally separate from `AGENTS.md`: this file records what exists now, where to find it, and what is still incomplete.

The September correctness/performance audit is recorded in [code-optimization-audit-2026-09-05.md](code-optimization-audit-2026-09-05.md). It covers cancellation and lifecycle cleanup, batch semantics, project I/O, shared model catalogs, geometry/structure work budgets, partial structure lineage, capture resources, and build verification. History replay and external MCP policy exceptions are explicitly recorded there.

## Latest delivery and validation (2026-09-07)

- Registry: **41 shared MCP tools + 1 built-in host-only plan tool (42 total)**. Current list: [mcp-tool-inventory.md](mcp-tool-inventory.md).
- `/mineagent` starts MCP; `/mineagent web` or `host` starts the browser host. Explicit `permission full` disables spatial edit boundaries without a selection. All commands remain operator/cheat permission level 2.
- Parallel cameras use explicit target/yaw/pitch/view height; no sandbox framing, automatic startup captures or fixed eight-view set.
- Added GPU depth and architectural section channels through the existing native/Fabric rendering APIs, with no new Sodium/Iris dependency. See [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md).
- `build captureGpuTest --offline` passed: **363 shared regression checks and 12 real-GPU/bytecode checks**, Java 21.0.11, NVIDIA RTX 5070 Ti Laptop GPU. Production artifact: `mineagent-1.21.10/build/libs/mineagent-1.0.0.jar`.
- `runClient --offline` launched the Fabric 1.21.10 development client; logs confirmed MineAgent 1.0.0 initialization, Indigo registration, and resource/audio loading. The existing test setup also loaded WorldEdit 7.4.0-beta-01+ae062ca. This verifies startup, not in-world capture behavior or Sodium/Iris compatibility.
- Next integration checks: explicit camera framing, depth alignment/metric distances, trapdoor/stair/slab sections and caps, unchanged player view during capture, and renderer-mod combinations. The game was left running for manual testing.

## Implemented Surfaces

| Area | Status | Main source files | Notes |
| --- | --- | --- | --- |
| Fabric project baseline | Implemented | `mineagent-1.21.10/build.gradle`, `mineagent-1.21.10/gradle.properties`, `mineagent-1.21.10/src/main/resources/fabric.mod.json` | Minecraft/Fabric/Loom/Java versions are fixed by project rule. Uses Mojang mappings and split environment source sets. |
| License alignment | Implemented | `mineagent-1.21.10/LICENSE` | License is GPL-3.0 aligned with WorldEdit compatibility goals. |
| Command permission gate | Implemented | `mineagent-1.21.10/src/main/java/com/tico/mineagent/command/MineAgentCommands.java` | The root `mineagent` and `/mineagent` command trees require permission level 2. |
| Sandbox selection | Implemented | `sandbox/SandboxSession.java`, `sandbox/SandboxSessions.java`, `tool/SandboxToolEvents.java`, `command/MineAgentCommands.java` | Sandbox is a hard agent boundary by default, not a WorldEdit selection. Supports netherite hoe selection tool, creative-mode default netherite hoe behavior, and player-selected sandbox permission modes: strict, manual expansion approval, auto expansion through air, and explicit full access without spatial edit boundaries. |
| Sandbox transform commands | Implemented | `command/MineAgentCommands.java`, `sandbox/SandboxSession.java` | `sel`, `expand`, `contract`, `shift`, `outset`, and `inset` modify the sandbox. Direction handling was adjusted to follow WorldEdit view-direction behavior, including vertical pitch thresholds. |
| Sandbox visualization | Implemented | `src/client/.../render/SandboxBoundaryRenderer.java`, `network/SandboxStatePayload.java`, `client/state/ClientSandboxState.java` | Blue sandbox bounds render through blocks, with stronger visible lines, ghosted occluded lines, and aligned subdivision grid. |
| Agent edit bounds visualization | Implemented | `src/client/.../state/ClientAgentEditBoundsState.java`, `network/AgentEditBoundsPayload.java`, `SandboxBoundaryRenderer.java` | Yellow bounding boxes accumulate for each successful affected operation in the current counted-operation batch. Red boxes preview requested sandbox expansion outside the current sandbox. Purple boxes mark sampled non-air blockers when auto-air expansion cannot approve silently. They clear when the next counted-operation batch starts, or when the agent completes, is cancelled, or times out. |
| Local Web host UI | Implemented | `web/MineAgentWebHost.java`, `command/MineAgentCommands.java`, `project/MineAgentProjectStore.java`, `sandbox/SandboxConfigStore.java` | `//mineagent web` (alias `host`) and `//mineagent web start` start a browser-facing local UI at `http://127.0.0.1:39320/`. The Web UI reads projects from the current save/player UUID, supports selecting existing projects as Continue, creating new projects as fresh runs, provider config, run control, continuation/sandbox-expansion approval, and global/project sandbox configuration. |
| Native agent UI | Legacy | `src/client/.../gui/MineAgentControlScreen.java`, `network/AgentUi*.java`, `client/state/ClientAgentUiState.java` | The old in-game Screen and packets still exist for compatibility, while `//mineagent web` launches the browser UI and the root `//mineagent` starts MCP. |
| Provider configuration | Implemented | `agent/AgentConfigStore.java`, `agent/AgentCredentials.java`, `network/AgentUiConfigurePayload.java`, `command/MineAgentAgentCommands.java` | UI and command configuration are in-memory per player. Environment fallbacks are supported for OpenAI and Anthropic. |
| Model selector | Implemented | `agent/AgentModelCatalog.java`, `MineAgentControlScreen.java`, `web/MineAgentWebHost.java` | Both UIs share provider model-list refresh, categorized errors and fallback defaults. Empty provider responses are explicitly labeled fallback. |
| Agent runtime loop | Implemented | `agent/AgentRuntime.java`, `agent/MineAgentToolRegistry.java`, `agent/AgentHostToolRegistry.java`, `agent/AgentRunLogger.java` | Provider calls run off-thread; Minecraft reads/writes are dispatched back to the server thread. Startup has no automatic capture; the model requests useful explicit viewpoints. The built-in host prepends `mineagent_update_plan` as a host-only planning/status tool, then appends the stable MCP tool list. Tool calls may arrive batched but execute sequentially. Runtime enforces max 16 counted operations, max 16 query calls, and a required capture after every 1-4 counted operations. After world-changing operations, later query/capture calls wait for a client world/render sync barrier before observing. Copy counts; mask/anchor setup and host plan updates do not. The loop pauses every 64 tool calls and requires player approval to continue. |
| OpenAI provider | Implemented | `agent/OpenAiResponsesProvider.java`, `agent/AgentConversationStateStore.java` | Uses Responses API, MineAgent function tools, hosted `web_search`, `tool_choice: auto`, `previous_response_id`, base64 image inputs for MineAgent captures, and clearer HTTP/network failure messages. The latest compatible `previous_response_id` is persisted per player/project in `conversation_state.json`, but it is restored only when the player explicitly starts with Continue for a selected project. MineAgent conservatively ignores it after 29 days and then falls back to project docs plus fresh screenshots. |
| Anthropic provider | Implemented | `agent/ClaudeMessagesProvider.java`, `agent/AgentConversationStateStore.java` | Uses Messages API, MineAgent tools, hosted `web_search_20250305`, correct tool-result ordering, base64 image inputs for MineAgent captures, and clearer HTTP/network failure messages. Claude local history is compacted and persisted per player/project in `conversation_state.json` without image payloads or large raw tool outputs, and is restored only when the player explicitly starts with Continue for a selected project. Anthropic web search still depends on provider/model support and Console enablement. |
| Backend run logs | Implemented | `agent/AgentRunLogger.java` | Writes detailed provider request/response/tool-call logs under the run directory. Intended for audit/debug, not for player-facing chat. |
| System prompt | Implemented | `agent/AgentSystemPrompt.java` | Forbids `~` coordinates, requires sandbox discipline, encourages reference search, palette-driven material choice, design docs, structure-component tracing, hard batch/capture self-review, masks, and aesthetic/geometric reasoning. |
| Standard MCP server | Implemented | `mcp/*`, `agent/MineAgentToolRegistry.java`, `command/MineAgentAgentCommands.java` | Local HTTP JSON-RPC endpoint supports `initialize`, `tools/list`, `tools/call`, `resources/list`, `resources/templates/list`, and `resources/read`. External hosts use the same stable MCP tool registry, while built-in host-only tools such as `mineagent_update_plan` remain outside external `tools/list`. |
| MCP resources | Implemented | `mcp/MineAgentMcpResources.java` | Exposes small read-on-demand resources: `sandbox://current`, `anchors://list`, `masks://list`, `history://recent`, `captures://index`, `structures://components`, `design://index`, `design://agent.md`, `design://brief.md`, `design://features`, `design://images`, and `palette://metadata`. Dynamic resource reads are allowed only for `design://features/<feature>.md` and `design://images/<image>.png`. Full palette reads are intentionally discouraged; use `mineagent_block_palette_query`. |
| Block read tools | Implemented | `agent/MineAgentToolRegistry.java` | `mineagent_block_find` scans a bounded selection for matching block states in a caller-specified axis order and returns the first N coordinates. `mineagent_block_debug_3x3` returns a small 3x3x3 sample around a point. Both respect Minecraft world bounds and are read-only. |
| Geometry tools | Implemented | `geometry/GeometryEditService.java`, `geometry/EditRegionLimiter.java`, `geometry/GeometryParameterParser.java`, `agent/MineAgentToolRegistry.java` | Box, ellipsoid/sphere, cylinder, single-block set, line, curve, and bounded Python procedural generation are exposed to the model. Region-shaped operations are clipped to sandbox/world height before traversal and protected by a synchronous traversal budget. |
| Region editing tools | Implemented | `edit/AgentEditService.java`, `geometry/EditRegionLimiter.java`, `clipboard/AgentClipboard.java`, `mask/AgentMaskResolver.java`, `agent/MineAgentToolRegistry.java` | Replace, move, copy, paste, stack, rotate, flip, source masks, target masks, and in-memory player clipboard are implemented. Region-shaped operations are clipped to sandbox/world height before traversal and stack/paste/transform traversal is budgeted. Rotate is limited to 90-degree steps; flip supports `yz`, `xy`, and `xz` planes through a reference coordinate. |
| Structure component trace | Implemented | `structure/*`, `sandbox/SandboxSession.java`, `clipboard/AgentClipboard.java`, `agent/MineAgentToolRegistry.java`, `mcp/MineAgentMcpResources.java` | `mineagent_structure_define` records named bbox-only structure components with hierarchy, pattern ids, and copy/transform lineage. It enforces the minimum component size rule: at least two dimensions >=2 and the third >=1. `copy`, `paste`, `stack`, `rotate`, and `flip` propagate traced components automatically. `mineagent_structure_compare_bboxes` compares two bounded selections for best translation/rotation/mirror match after the model has first used visual capture to estimate the target area. `mineagent_structure_sequence_optimize` solves nested repeated structure length choices for model planning. The trace is saved as JSON under `mineagent-logs/structures/` and exposed through `structures://components`. |
| Design support docs | Implemented | `design/DesignDocumentStore.java`, `project/MineAgentProjectStore.java`, `agent/MineAgentToolRegistry.java`, `mcp/MineAgentMcpResources.java` | `mineagent_project_list/select`, `mineagent_design_doc_write/read`, and `mineagent_design_image_delete` manage restricted project folders under `saves/<world>/mineagent/players/<player_uuid>/projects/<project_id>/`. `agent.md` stores high-priority player/world working rules; `brief.md` stores design analysis; `features/feature_<slug>.md` stores specific feature/reference notes. Up to 64 feature docs and 128 images are allowed. Images are written only under `images/`, auto-resized to max 2048x2048, and exposed through design resources. |
| Sandbox config persistence | Implemented | `sandbox/SandboxConfigStore.java`, `sandbox/SandboxSession.java`, `web/MineAgentWebHost.java` | The Web UI can save a global player sandbox at `players/<uuid>/global_sandbox.json` and per-project sandboxes at `projects/<project_id>/sandbox.json`. Project sandbox config is applied first when a project is selected; if absent, MineAgent falls back to the global sandbox. |
| Prototype sandbox | Implemented | `sandbox/SandboxSession.java`, `geometry/EditRegionLimiter.java`, `geometry/GeometryEditService.java`, `edit/AgentEditService.java`, `agent/MineAgentToolRegistry.java`, `mcp/MineAgentMcpResources.java` | `mineagent_prototype_sandbox_create` creates a child edit boundary inside the main sandbox for detail prototyping. While active, all world/block edit tools are clipped to the prototype sandbox instead of the full main sandbox. Limits: max 4096 blocks, max 64 blocks on any dimension, max 128 successful edit records before clearing/recreating. `mineagent_prototype_sandbox_clear` restores full-sandbox editing. |
| Reusable masks | Implemented | `mask/AgentMaskDefinition.java`, `mask/AgentMaskResolver.java`, `agent/MineAgentToolRegistry.java` | Supports all/none/existing/air/solid/blocks/not_blocks/any_of/all_of/not plus final inversion. |
| Coordinate anchors | Implemented | `sandbox/SandboxSession.java`, `geometry/GeometryParameterParser.java`, `agent/MineAgentToolRegistry.java` | Multiple anchors can be defined in one tool call. Coordinates accept absolute `x,y,z`, `@anchor`, and `@anchor+dx,dy,dz`; `~` is rejected. |
| Raycast perception | Implemented | `src/client/.../raycast/*`, `network/Raycast*.java`, `agent/MineAgentToolRegistry.java` | Captures color, depth, block-id color map, and XYZ position map from the current client camera. Supports sandbox/free modes and distinguishes air from out-of-sandbox. Entities are skipped. Images are saved locally under `mineagent-logs/captures/`. |
| GPU screenshot perception | Implemented | `src/client/.../capture/ClientGpuCapture.java`, `network/GpuCapture*.java` | Explicit perspective/parallel cameras preserve the existing offscreen flow, overlay suppression and temporary lighting normalization. Optional aligned depth; no sandbox framing or fixed view count. |
| GPU depth | Implemented; in-world verification pending | `ClientDepthCapture.java`, `CapturePasses.java`, `GameRendererCaptureMixin.java`, `capture/DepthValues.java` | Reads scene depth before the hand clear, preserves float bits through RGBA8, and saves preview PNG, metric PFM and calibration JSON. Fenced GPU readback; background CPU conversion/encoding. |
| Architectural sections | Implemented; in-world verification pending | `ClientSectionCapture.java`, `CapturePasses.java`, `capture/SectionGeometry.java`, `capture/CaptureChannels.java` | Fabric public model tessellation into a private bounded mesh, arbitrary plane clipping and optional orange caps. Independent camera; no world/player-mesh edits. Limits and omitted rendering are reported. |
| Block palette lookup | Implemented | `palette/BlockPaletteIndex.java`, `src/main/resources/data/mineagent/minecraft_block_color_palette.csv`, `agent/MineAgentToolRegistry.java` | Agent can query visual/color/geometry block metadata before selecting block states. |
| Mesh/surface/model tools | Implemented; live game validation pending | `agent/AgentMeshTools.java`, `geometry/mesh/*`, `GeometryEditService.placeMesh` | Three consolidated MoreScript-derived tool interfaces (shape, surface, mesh/OBJ) with `refine=false/true` cover 12 shapes, control-point surfaces/hulls, project-local OBJ/MTL/UV import, non-full block fitting and Oklab texture/material matching. Common Java backend; no Axiom/Rust dependency. Actual state masks, clipping, target masks, one-record history and batch metadata are integrated. See [mcp-mesh-tools.md](mcp-mesh-tools.md) for defaults, budgets and limitations. |
| Edit history | Implemented | `history/*`, `geometry/GeometryEditService.java`, `edit/AgentEditService.java`, `sandbox/SandboxSession.java` | Successful MineAgent edits record before/after block snapshots for in-memory per-player undo/redo. Model-facing undo/redo are one record per call; batches are not atomic history units. Replay warns when it detects possible conflicts from outside edits. |
| Manual geometry/test commands | Partially implemented | `command/MineAgentGeometryCommands.java`, `command/MineAgentCommands.java` | Manual commands cover anchors, box, ellipsoid/sphere, cylinder, raycast, GPU capture, and undo/redo. MCP-only tools still need manual command wrappers for line, curve, replace, move, copy, paste, stack, masks, palette query, and single-block set if manual in-game testing is required for all tools. |

## Current External MCP Tool List

Source of truth: `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/MineAgentToolRegistry.java`.

Built-in host-only tool:

- `mineagent_update_plan`
  - Source: `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentHostToolRegistry.java`
  - Scope: built-in OpenAI/Claude loop only; not exposed through external MCP `tools/list`.

Read/session tools:

- `mineagent_get_sandbox`
- `mineagent_set_anchor`
- `mineagent_block_palette_query`
- `mineagent_block_find`
- `mineagent_block_debug_3x3`
- `mineagent_raycast_capture`
- `mineagent_virtual_camera_capture`
- `mineagent_orthographic_capture`
- `mineagent_depth_capture`
- `mineagent_section_capture`

Mask tools:

- `mineagent_mask_define`
- `mineagent_mask_list`
- `mineagent_mask_delete`

Geometry tools:

- `mineagent_set_block`
- `mineagent_python_execute`
- `mineagent_python_snapshot`
- `mineagent_line`
- `mineagent_curve`
- `mineagent_shape_generate`
- `mineagent_surface_generate`
- `mineagent_mesh_fit`

Region tools:

- `mineagent_replace`
- `mineagent_move`
- `mineagent_copy`
- `mineagent_paste`
- `mineagent_stack`
- `mineagent_rotate`
- `mineagent_flip`
- `mineagent_undo`
- `mineagent_redo`

Structure/design tools:

- `mineagent_prototype_sandbox_create`
- `mineagent_prototype_sandbox_clear`
- `mineagent_project_list`
- `mineagent_project_select`
- `mineagent_structure_define`
- `mineagent_structure_list`
- `mineagent_structure_compare_bboxes`
- `mineagent_structure_sequence_optimize`
- `mineagent_design_doc_write`
- `mineagent_design_doc_read`
- `mineagent_design_image_delete`

## Important Runtime Semantics

- Sandbox mode raycast clips the ray against the sandbox AABB before traversal. A pixel can be `out_of_sandbox` when the ray never enters the sandbox, or `air` when it enters but finds no hit.
- The four raycast channels are derived from one ray traversal per pixel, not separate passes for each channel.
- Raycast color uses client-side baked-model texture sampling where possible. It does not reproduce GPU shaders, entities, block entities, connected-texture renderers, Iris/Sodium/Voxy-specific output, or other custom renderer effects.
- The agent model receives raycast metadata and, when the provider/model supports image input, the generated PNGs are attached to the next provider request.
- Raycast PNGs are also saved locally in `mineagent-logs/captures/` with a `captures.jsonl` index.
- GPU capture uses the client's normal renderer into an offscreen render target, so it reflects the local client render stack more than CPU raycast does. Color is a visual screenshot; optional GPU scene depth is a separate channel, not the CPU raycast block-id/XYZ system.
- Ordinary GPU color captures suppress MineAgent blue/yellow visualization overlays and vanilla targeting outlines. They apply temporary night-vision normalization during the render and restore the previous client effect state afterward.
- Parallel/depth cameras use true orthographic projection with explicit target, yaw, pitch and view height; no bounds determine framing.
- Section read-region bounds and the clipping plane are independent of the parallel camera; region/work limits remain active in full mode.
- Sandbox permission mode defaults to `strict`. `manual_expand` pauses the tool call and asks the player before expanding to contain an outside-sandbox operation. `auto_expand_air` expands automatically only when the added area is all air; otherwise it falls back to the same manual approval flow and marks sampled non-air blockers in purple.
- Capture result `warnings` are reserved for actionable issues such as invalid parameters, clipping, risky free raycast, or sync failures. Static capture facts are returned as `notes` to keep warning logs readable.
- Neither built-in nor external hosts receive automatic startup images. Models choose explicit viewpoints; the built-in post-edit cadence is unchanged.
- The agent model receives GPU capture metadata and, when the provider/model supports image input, the generated PNGs are attached to the next provider request.
- GPU capture PNGs are also saved locally in `mineagent-logs/captures/` with the same index.
- `mineagent_python_execute` replaces the retired expression tool with CPython loops/functions, MoreScript helper rewrites, per-block callbacks and registered geometry calls. It runs alone in its outer batch; at most 16 expanded operations receive automatic captures after every 1–4 operations. See [mcp-python-api.md](mcp-python-api.md).
- The Web UI treats selecting an existing project as Continue and creating a project as a fresh run. Fresh runs do not load old provider state. Continue requires an existing project id and then tries to restore that project's `conversation_state.json`; if the stored provider state is incompatible or expired, the fallback prompt tells the model to read `design://agent.md`, `design://brief.md`, `design://features`, and rely on fresh screenshots.
- Agent tool batches are validated before execution. Every 1-4 counted operations must be followed by one capture call in that same batch; otherwise counted operations are rejected before execution. Mask/anchor setup calls do not count toward this cadence, but still report success/failure normally.
- `mineagent_update_plan` is a built-in host-state tool for the native UI progress panel. It is not a world edit, not a counted operation, not a capture, and not part of the external MCP tool inventory.
- If a write operation succeeds and a later tool in the same batch is a read-only query or capture, MineAgent waits for the client to acknowledge prior packets after a short client-tick buffer before executing that observation. This reduces stale screenshots where edits succeeded server-side but were not rendered client-side yet.
- After a non-query tool failure in a batch, later non-query calls are skipped and reported to the model, while read-only query calls may still run.
- Model web search is provider-hosted. It is not a MineAgent MCP tool and cannot be called if the active provider/model/key does not support it.
- World writes use normal Minecraft block placement/update behavior. There is no FAWE-style async edit queue, relight suppression, physics suppression, or persistent history database yet.
- Geometry and region tools report warnings, clipping, skipped counts, affected bounds, and changed/unchanged counts so the model can self-correct after partial operations. Region-shaped writes clip candidate AABBs before traversal and reject oversized synchronous edits.
- Structure component tracing is metadata-only. It never stores block snapshots; it records where named structure components are, how they nest, and which pattern family/copy transform connects repeated pieces.
- MineAgent design docs are restricted to the current save's per-player project folder under `saves/<world>/mineagent/players/<player_uuid>/projects/<project_id>/`. They cannot read/write arbitrary player files or another player's project files. `agent.md` is for durable high-priority working rules and player preferences; design analysis belongs in `brief.md` and feature docs.
- An active prototype sandbox changes the effective edit boundary for block/world edit tools only. It does not resize the main sandbox and does not invoke sandbox expansion approval; out-of-prototype writes are clipped/skipped until the prototype is cleared.

## Known Gaps And Risks

1. Undo/redo is in-memory only, one record at a time, and conflict handling is warning-based; it is not a persistent WorldEdit-grade history database. Bounded-mode history outside the active boundary is now rejected intact before writes; full mode permits spatially unrestricted replay. Persistent history remains unfinished.
2. External MCP host mode does not yet enforce the built-in host's required capture cadence across independent `tools/call` requests.
3. All hosts request visual context explicitly; external MCP still lacks the built-in cross-call capture cadence.
4. Provider image attachment now exists for OpenAI/Anthropic image-capable models, but it is best-effort and can fail if the selected model/account rejects image input.
5. Manual command coverage is incomplete compared with MCP coverage.
6. Legacy primitive placement patterns are single block states. The mesh tools can choose different geometry states/materials per cell; weighted/random WorldEdit-style patterns remain unimplemented.
7. Python requires CPython 3.10+ on the server machine. It has explicit time/memory/source/read/plan limits; arbitrary packages, OS/files/network and private attributes are unavailable. Axiom-only Metaball/Splatter use disclosed substitutes, and Axiom palette flags are unsupported.
8. Clipboard is per-player in-memory only and has no named/persistent library.
9. Provider-hosted web search behavior depends on provider accounts, supported models, and network access.
10. API keys are not persisted, but command-based configuration can still leak through Minecraft/server logs.
11. Raycast is CPU-side and may be expensive at 512 resolution. It should remain a batch-level inspection tool, not an every-edit loop.
12. GPU capture compatibility for shaders, Voxy-like distance rendering, and renderer replacement mods is best-effort because it reuses Minecraft's active client renderer and offscreen target redirection.
13. CPU raycast compatibility for rendering-heavy setups is limited because it samples Minecraft world/block data, not the final GPU frame.

14. Section captures omit fluids, entities and special block-entity rendering. Translucent geometry is opaque; alpha-texture holes and overlapping/non-manifold elements can make caps approximate. In-world validation remains pending.

## Related Docs

- [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md): capture API, rendering paths, limitations and verification.
- [full-access-and-orthographic-camera.md](full-access-and-orthographic-camera.md): command/full-mode and camera migration.
- `docs/mcp-tool-inventory.md`: current model-facing tool list.
- `docs/mcp-geometry-api.md`: coordinate rules, geometry/region tool schemas, and WorldEdit reference paths.
- `docs/agent-tool-loop-mcp-architecture.md`: provider loop, tool dispatch, hosted search, UI, and runtime architecture.
- `docs/mineagent-standard-mcp-server-strategy.md`: external MCP transport, lifecycle, registry, resource, and host-mode strategy.
- `docs/mineagent-codex-style-visible-plan.md`: built-in host visible plan design.
- `docs/server-version-security-tracker.md`: deferred security hardening items for a future multiplayer/server-mode milestone.
- `docs/worldedit-fawe-architecture-analysis.md`: WorldEdit/FAWE design notes and optimization references.
- `docs/minecraft-camera-capture-strategies-analysis.md`: camera/raycast/offscreen capture strategy analysis.

## Geometry consolidation (2026-09-06)

At this September 6 milestone the registry exposed 39 shared tools plus the built-in-only `mineagent_update_plan` (40 total); the current count is 41 + 1 after adding depth and section captures. Seven overlapping tool names were removed; migration examples are in [mcp-mesh-tools.md](mcp-mesh-tools.md). MoreScript-derived geometry is shared between coarse block-center generation and refined non-full fitting. Manual ellipsoid/cylinder commands also use that mesh occupancy engine; exact manual box filling, paths and region editing retain their distinct algorithms. Python calls the shared tool implementations; the old expression parser has been deleted.

Palette queries and mesh coloring now share Oklab conversion. Both still use the bundled CSV. MoreScript itself builds average particle-texture colors and associates full-block colors with slab/stair/wall families; it does not supply a rendered multi-view palette. The bundled per-face/geometry metadata is retained.

Validation after consolidation (2026-09-06): `check build --offline` passed on the fixed Java 21 stack with **277 regression checks**. Coverage includes exact one-cell/nonuniform boxes, coarse/refined sampling, 2:1 ramp mode switching, registration removal/count/uniqueness, input conflicts, shared Oklab query scoring, and existing geometry/asset checks. No live Minecraft visual/neighbor-update validation was performed.


## Python scripting migration (2026-09-06)

Implemented `mineagent_python_execute` and registered `mineagent_python_snapshot`; removed `mineagent_gen`, its handler and `WorldEditExpression` parser. All 68 MoreScript domain scripting names have Python implementations/aliases, alongside `include`, context globals, `print` and discoverable signatures through `api_help()`. Geometry wrappers share the existing three mesh tools and path/region tools. Bulk `mineagent_set_block` validates all entries before placement and records each contiguous placement group as one edit.

The fresh CPython worker prepares a data-only plan under code, time, memory and output limits. World reads are explicit snapshots with staged-block visibility; reads after opaque geometry edits require a new invocation. Java expands the plan through the registered sequential tool path and enforces operation/capture limits. Failures report partial execution and preserve per-operation undo; unsynchronized edits remain marked for subsequent read barriers, including after a failed wrapper.

MoreScript's open-source Rust noise formulas are rewritten in Python with floating-point differences documented. Axiom-only Metaball/Splatter are explicitly warned substitutes. Palette lookup still uses the bundled catalog and Oklab, without Axiom flags or rendered material semantics. No Lua, Axiom or native noise runtime is introduced. API documentation: [mcp-python-api.md](mcp-python-api.md). Final validation: `check build --offline` passed on the fixed Java 21 stack with **305 regression checks**, including real CPython process tests for modules, geometry plans, snapshot/staged reads, color/noise helpers, morphology, instruction/memory limits, prohibited access, wrapper exclusivity and automatic capture placement. Runtime/source JARs contain all three Python resources and GPL notices, and no retired expression parser. No live Minecraft placement/capture test was performed.

## Block material analysis — 2026-10-04

The existing palette query now exposes `materials`, `nearest` and `dense` analysis
modes through the same read-only agent/MCP path. Shared Java services provide eight
colour spaces, independent per-channel material variance (shortest-arc hue), four
native geometry classes, exact texture/tint families with cake grouping, bilingual
fuzzy search and historical numeric IDs. Dense matching reserves every filtered
material before bounded inverse nearest filling and returns paged colour-space
cells, never world placements. The mod embeds its own 1,163-type analysis catalog.
Legacy CSV queries and existing mesh/Python Oklab behaviour remain compatible.
See [block-color-analysis.md](block-color-analysis.md) for parameters, algorithms,
data limitations and regression coverage.

Validation on 2026-10-05: `check build --offline` passed, **1,472 regression
checks**; both JARs contain the independent analysis catalog and services.
