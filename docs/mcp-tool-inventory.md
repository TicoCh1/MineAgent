# MineAgent MCP Tool Inventory

Updated 2026-10-13. There are **41 shared MCP tools plus one built-in host-only tool (`mineagent_update_plan`), 42 total**. This document lists tools exposed through `MineAgentToolRegistry`; provider web search and resources are not included in that count.

The read-only `modeling://workflow` resource exposes the shared native-geometry/material guide. MCP initialization instructions reference it; shape/surface/mesh, palette, Python and isolated-block descriptions reinforce the same priorities. It does not add a tool or persistent Blender object API. See the workspace-root [cold-context trials](../../docs/prompt-evaluation-2026-10-13/README.md).

Source of truth:

- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/MineAgentToolRegistry.java`
- `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentSystemPrompt.java`
- Current broader progress ledger: `docs/current-implementation-status.md`

The model sees the tools in this registry plus any provider-hosted tools enabled by the selected provider. Provider-hosted web search is not a MineAgent MCP tool; it is added by the OpenAI/Anthropic adapter when supported.

Startup does not automatically capture images. The model chooses explicit camera targets, angles and number of views. The built-in post-edit capture cadence remains enforced; camera framing is independent of the sandbox.

## Batch Runtime Policy

The model may return multiple MineAgent tool calls in one model turn. MineAgent executes them one by one in the listed order, but validates the whole batch first.

Hard runtime limits:

- At most 16 counted operations per batch.
- At most 16 read-only non-capture query calls per batch.
- Counted operations are world/block edit tools plus `mineagent_copy`, `mineagent_undo`, and `mineagent_redo`.
- `mineagent_copy` counts because it changes the session clipboard used by later paste/stack work.
- Setup calls such as `mineagent_set_anchor`, `mineagent_mask_define`, and `mineagent_mask_delete` do not count toward the operation limit or capture cadence, but the model must check and mention whether each one succeeded before relying on it.
- Query calls do not count against the operation limit.
- Capture tools are not query calls.
- After every group of 1-4 counted operations, the batch must include one capture call before the next counted-operation group or before the batch ends.
- Valid required capture tools are `mineagent_raycast_capture`, `mineagent_virtual_camera_capture`, `mineagent_orthographic_capture`, `mineagent_depth_capture`, and `mineagent_section_capture`.
- If the capture rule is violated, MineAgent rejects the non-query calls before edits execute. Read-only query calls may still run when the query-count limit is not violated.
- If any non-query call fails during execution, including setup calls, later non-query calls in that same batch are skipped; query calls may still run.
- After a successful world-changing operation, any later read-only query or capture in the same batch waits for a client world/render sync barrier before it runs. This is meant to prevent stale raycast/GPU captures from observing the pre-edit client frame.
- Undo/redo remain one edit record at a time. A batch is not a single undo unit.

The intended counted-operation shape is: up to four counted operations, one capture, up to four counted operations, one capture, and so on. Setup calls may appear before a counted-operation group, but their success/failure still has to be read. The model should write visible text before each edit batch describing the design plan and the criteria it will use to judge the capture feedback.

## Safety And Session

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_get_sandbox` | Implemented | Read the current sandbox bounds, selector state, dimension, player block position, anchors, masks, and clipboard summary. |
| `mineagent_set_anchor` | Implemented | Create or replace one or more named coordinate anchors for later `@anchor+dx,dy,dz` coordinates. |

Coordinate rule: MCP tools accept absolute `x,y,z` or named anchor coordinates. Player-relative `~` coordinates are forbidden and rejected by the parser.

## Block Queries

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_block_find` | Implemented | Scan a bounded selection for blocks matching a requested block id and optional blockstate filters, using a caller-specified axis order such as `+x,-z,+y`, and return the first N coordinates. |
| `mineagent_block_debug_3x3` | Implemented | Return a 3x3x3 JSON sample of block ids/states around one point for local debugging. |

These tools are read-only and respect Minecraft world bounds. They can inspect outside the sandbox when the host/player permits broader observation, but they must not read invalid world coordinates.

## Perception

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_raycast_capture` | Implemented | Request client-side raycast perception with aligned color, depth, block-id, and xyz-position channels shown in the MineAgent UI. |
| `mineagent_virtual_camera_capture` | Implemented | Request one clean GPU-rendered ordinary perspective screenshot from an arbitrary virtual camera position/rotation without moving the player. |
| `mineagent_orthographic_capture` | Implemented | One explicit parallel/axonometric camera; optional aligned GPU depth. |
| `mineagent_depth_capture` | Implemented; in-world validation pending | Parallel color + GPU depth PNG, metric PFM and calibration JSON. |
| `mineagent_section_capture` | Implemented; in-world validation pending | Independent parallel camera and arbitrary cutting plane over a bounded private model mesh, with optional caps and depth. |
| `mineagent_block_palette_query` | Implemented | Legacy CSV queries plus bilingual material search, four geometry classes, eight colour spaces, independent channel variance and paged inverse dense matching. See [block-color-analysis.md](block-color-analysis.md). |

Allowed raycast settings:

- `mode`: `sandbox` or `free`; models should prefer `sandbox`.
- `resolution`: `128`, `256`, or `512`.
- `fov_degrees`: `45`, `60`, `75`, or `90`.

Allowed GPU capture settings:

- Perspective: explicit `x`, `y`, `z`, `yaw_degrees`, `pitch_degrees`, `width`, `height`, `fov_degrees`. Dimensions/FOV default to 512x512/60 and are clamped to width 256..1920, height 256..1080, FOV 30..90.
- Parallel/depth: required `target`, `yaw_degrees`, `pitch_degrees`, `view_height`, `width`, `height`. Target is an absolute/anchor block coordinate, centered in the image. View height is 0.25..4096 world blocks; pixel dimensions use the same bounds, validated strictly. No FOV or sandbox framing.
- Existing perspective/parallel tools accept optional `include_depth`, `depth_near` (0), `depth_far` (256). The depth shortcut always includes depth. Preview requires `0 <= near < far <= 65536`; raw PFM values are unclamped camera-forward distance in blocks, with background NaN.
- Section adds required `region_pos1`, `region_pos2`, `plane_point`, `plane_normal`, `keep_side` (`positive`/`negative`), and `cap`. Region limits: 32,768 blocks, 128 per axis, loaded chunks and world bounds. These limits also apply in full permission mode. The plane uses exact numeric XYZ arrays; its point may be fractional.
- Section geometry is private and does not edit blocks or player chunk meshes. It omits fluids, entities and special block-entity rendering, renders translucent model fragments as opaque, and reports open/approximate cap limitations. Ordinary screenshots retain the existing overlay suppression and temporary lighting normalization.
- Color/depth PNGs are shown in the UI and attached to image-capable provider/MCP results. PNGs, PFM and calibration JSON are saved under the run directory in `mineagent-logs/captures/`, indexed by `captures.jsonl`. `capture_metadata` carries channel details, file paths and limitations.
- `warnings` are reserved for actionable corrections, omissions, risky modes or failures; informational details use `notes`.
- The retired `mineagent_sandbox_isometric_capture` is no longer registered. There is no fixed eight-view set.

Examples and implementation details: [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md), [mcp-geometry-api.md](mcp-geometry-api.md).

Palette query behavior:

- Returns at most 16 series packages. One material family, such as `oak_planks` or `smooth_sandstone`, occupies one result slot.
- Color ranking uses shared Oklab distance, with a 0.025 penalty per construction-priority tier; color values still come from the bundled CSV, not live rendered views.
- Color search ignores block-entity style blocks and ranks packages by color plus construction usefulness: same-face full cubes, different-face full cubes, slabs/stairs, self-supporting irregulars, then dependent irregulars.
- Default returned fields are intentionally limited to series ids, block ids, shape description, geometry details, average color, face color summary, and different faces.
- The model must explicitly request `extra_columns` for less common CSV fields such as `model_sources`, `texture_sources`, `confidence`, or `notes`; it should normally pass `[]`.

## Reusable Masks

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_mask_define` | Implemented | Define or replace a session mask. |
| `mineagent_mask_list` | Implemented | List all session masks. |
| `mineagent_mask_delete` | Implemented | Delete a session mask. |

Supported mask modes: `all`, `none`, `existing`, `air`, `solid`, `blocks`, `not_blocks`, `any_of`, `all_of`, `not`, plus final `invert`.

## Geometry Generation

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_set_block` | Implemented | Set one coordinate or a validated bulk list of up to 65,536 positions, subject to the selected permission mode and world/work limits. |
| `mineagent_python_execute` | Implemented | Run Python modelling code, expand at most 16 registered operations, and automatically capture after each 1–4 operations. |
| `mineagent_python_snapshot` | Implemented | Read catalog/palette/context and optional bounded world cells for Python planning. |
| `mineagent_line` | Implemented | Draw a filled voxel line segment between two explicit points. |
| `mineagent_curve` | Implemented | Draw a filled voxel curve through three or more explicit points. |

In strict/manual-expand/auto-expand modes, geometry tools enforce the active sandbox. Explicit full permission disables sandbox/spatial edit boundaries without requiring a selection; world bounds, masks, history and work budgets remain.

`mineagent_python_execute` replaces the old expression tool. Python supports loops, reusable functions, MoreScript helper aliases, explicit snapshots and registered geometry calls. The wrapper must be the only tool in its batch; its expanded operations retain capture cadence, per-operation history and failure reporting. It requires an installed CPython 3.10+ executable. See [mcp-python-api.md](mcp-python-api.md) for the full API, runtime limits, examples and compatibility differences.


## Mesh, Surface and Texture Generation

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_shape_generate` | Implemented | Unified box/sphere/ellipsoid/cylinder and other primitives. refine=false for coarse occupancy; refine=true for non-full fitting. |
| `mineagent_surface_generate` | Implemented | Convex hull, polygon, strip/fan and bilinear/Catmull-Rom/Bezier control nets with thickness. |
| `mineagent_mesh_fit` | Implemented | Inline mesh or project-local OBJ/MTL/UV generation; optional coloring and non-full refinement. |

All three are counted world-edit tools that require a sandbox in bounded modes; full mode requires no selection. They share masks/history and render synchronization. `preview` provides bounded wireframe data but retains counted metadata. Detailed arguments, defaults, examples, asset confinement, sampling limits and known gaps: [mcp-mesh-tools.md](mcp-mesh-tools.md).

## Region Editing

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_replace` | Implemented | Replace blocks inside an inclusive box, using `from_blocks`, a named source mask, or both. |
| `mineagent_move` | Implemented | Move a source box by `to_reference - from_reference`, clearing the source and overwriting the target. |
| `mineagent_copy` | Implemented | Copy a source box to the player-session clipboard, optionally filtered by a source mask. |
| `mineagent_paste` | Implemented | Paste the session clipboard at a reference point, optionally filtered by a target mask. |
| `mineagent_stack` | Implemented | Repeat a source box along a strict axis, with separate source and target masks. |
| `mineagent_rotate` | Implemented | Rotate blocks in an explicit bbox around a reference point, limited to 90-degree steps. |
| `mineagent_flip` | Implemented | Mirror blocks in an explicit bbox across a `yz`, `xy`, or `xz` plane through a reference coordinate. |
| `mineagent_undo` | Implemented | Undo one MineAgent edit record using before/after block snapshots. |
| `mineagent_redo` | Implemented | Redo one previously undone MineAgent edit record. |

Mask direction matters:

- Source masks filter what is copied or moved from the source region.
- Target masks filter which existing target positions may be overwritten.
- In bounded permission modes the sandbox remains a hard write boundary and cannot be widened by a mask. Full permission explicitly disables that boundary.

## Structure, Project, And Design Tools

| Tool | Status | Purpose |
| --- | --- | --- |
| `mineagent_prototype_sandbox_create` | Implemented | Create a temporary child edit sandbox inside the main sandbox for detail prototyping. |
| `mineagent_prototype_sandbox_clear` | Implemented | Clear the active prototype sandbox and return edits to the main sandbox boundary. |
| `mineagent_project_list` | Implemented | List current per-player projects for the active save. |
| `mineagent_project_select` | Implemented | Select a per-player project, optionally as a continuation target. |
| `mineagent_structure_define` | Implemented | Record a bbox-only named structure component and infer parent/child hierarchy. |
| `mineagent_structure_list` | Implemented | Return the current structure-component trace tree. |
| `mineagent_structure_compare_bboxes` | Implemented | Compare two bounded selections for best translation/rotation/mirror similarity and return an exact match transform when found. |
| `mineagent_structure_sequence_optimize` | Implemented | Solve nested repeated structure sequence lengths against model-specified constraints, returning the closest ranked candidates. |
| `mineagent_design_doc_write` | Implemented | Write restricted per-project `agent.md`, `brief.md`, feature docs, or bounded images. |
| `mineagent_design_doc_read` | Implemented | Read restricted per-project design helper docs. |
| `mineagent_design_image_delete` | Implemented | Delete unneeded per-project design images when the image limit is reached. |

Design docs are restricted to `saves/<world>/mineagent/players/<player_uuid>/projects/<project_id>/`. The tool layer prevents one player/project from reading or writing another player's project files, and the MCP resource layer exposes the same project-scoped tree through `design://...` resources.

## Common Result Fields

World-editing tools return counts such as:

- `candidates`
- `changed`
- `unchanged`
- `skipped_outside_sandbox`
- `skipped_outside_world`
- `skipped_by_mask`
- `clipped`
- `has_affected_bounds`
- `affected_bounds`
- `warnings`
- `notes`
- `undo_records`
- `redo_records`

These fields are meant to let the agent correct itself after partial clipping, masking, or rounded input values.

## Provider-Hosted Tools And Runtime Features

These are active runtime capabilities, but they are not MineAgent MCP tools:

- OpenAI hosted web search is attached by `OpenAiResponsesProvider` when using the OpenAI Responses API path.
- Anthropic hosted web search is attached by `ClaudeMessagesProvider` when using a supported Claude model/account configuration.
- The native MineAgent UI can refresh provider model ids from OpenAI/Anthropic model-list endpoints and falls back to bundled model lists when refresh fails.
- The native MineAgent UI displays raycast image channels, ordinary GPU capture screenshots, conversation/activity state, expandable tool calls, and continuation approval state.
- Backend run logs are written by `AgentRunLogger` under the Minecraft run directory for audit/debug. Capture PNGs are saved beside them under `mineagent-logs/captures/`.

Important limitation: image attachment depends on the selected provider/model accepting image input. If a provider rejects image content, the agent run fails with the provider's error and the saved PNGs remain available in local logs.

## Manual Command Parity

Manual in-game commands currently cover:

- Sandbox setup and transforms: `//mineagent tool`, `sel`, `expand`, `contract`, `shift`, `outset`, `inset`.
- Host setup/control: `//mineagent` starts MCP; `//mineagent web` (alias `host`) starts the browser host. `//mineagent permission full` selects unrestricted spatial access; all command roots require operator/cheat permission level 2.
- Agent setup/control: `//mineagent config`, `//mineagent agent start/status/stop`.
- Raycast testing: `//mineagent raycast`.
- GPU capture testing: `//mineagent capture camera ...`, `capture axo|parallel|orthographic "x,y,z" yaw pitch view_height [width height]`, `capture depth` with the same camera syntax, and `capture section <JSON>`.
- History testing: `//mineagent undo [steps]` and `//mineagent redo [steps]`; model-facing undo/redo are clamped to one record per call.
- Geometry smoke tests: `//mineagent anchor`, `//mineagent gen box`, `//mineagent gen sphere/ellipsoid`, and `//mineagent gen cylinder`.

Manual command wrappers are still missing for some model-facing tools: `mineagent_set_block`, masks, palette query, line, curve, replace, move, copy, paste, and stack.
