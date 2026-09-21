# MineAgent MCP Geometry and Region Edit API

This document records the geometry-generation and WorldEdit-style region edit surface exposed through MineAgent's built-in host loop and external MCP tool registry.

The three consolidated shape/surface/mesh interfaces are documented separately in [mcp-mesh-tools.md](mcp-mesh-tools.md). They adapt MoreScript's requested capabilities through MineAgent's registry, clipping, masks and history. For these unified interfaces, their local mesh/control-point offsets preserve fractional coordinates; the absolute/named-anchor origin still uses the existing coordinate parser.

For the current project-wide implementation ledger, see `docs/current-implementation-status.md`.

## Design Rule

MineAgent does not treat the current sandbox as a WorldEdit selection. The sandbox is a non-optional hard write mask. Every generated block candidate is tested against the sandbox before it can mutate the world, similar to WorldEdit's `MaskingExtent` / `gmask` idea, but stricter because MineAgent's sandbox is a safety boundary rather than a user preference.

Reference code:

- WorldEdit set command: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/RegionCommands.java`
- WorldEdit replace/move commands: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/RegionCommands.java`
- WorldEdit clipboard commands: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/ClipboardCommands.java`
- WorldEdit global mask command: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/GeneralCommands.java`
- WorldEdit mask gate: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extent/MaskingExtent.java`
- WorldEdit block/existing masks: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/function/mask/BlockMask.java`, `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/function/mask/ExistingBlockMask.java`
- WorldEdit copy operation: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/function/operation/ForwardExtentCopy.java`
- WorldEdit line/curve commands: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/RegionCommands.java`
- WorldEdit line/spline rasterization: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java`
- WorldEdit interpolation references: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/math/interpolation/`
- Historical voxel cylinder/sphere reference (superseded by MoreScript mesh occupancy): `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java`
- WorldEdit expression generation: `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/GenerationCommands.java` and `git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/internal/expression/`

## Coordinate Rules

Every MCP-exposed geometry tool must accept coordinates in one of these explicit forms:

- Absolute block coordinate: `x,y,z`, for example `10,64,-3`.
- Anchor-relative coordinate: `@anchor+dx,dy,dz`, for example `@house_origin+5,0,-2`.
- Exact anchor coordinate: `@anchor`.

MineAgent forbids player-relative `~` coordinates. This is a hard rule for both MCP tools and MineAgent command parsing because agent actions must be reproducible and must not depend on the player's current position.

Coordinates are block coordinates and must be integers. If a model provides a decimal coordinate, MineAgent rounds it to the nearest integer and reports a warning in the operation response. Radii may be decimal values. Unified shape parameters, scales and local mesh coordinates are continuous. The old manual command parsers still round heights/sizes and report corrections.

Anchor names currently allow letters, digits, and underscore. Avoid hyphen because `@anchor-1,0,0` would be ambiguous with a negative offset.

## Sandbox And Mask Semantics

Geometry write pipeline:

1. Generate candidate block positions from the requested geometry.
2. Deduplicate symmetric candidates.
3. Reject candidates outside the current sandbox.
4. Reject candidates outside world build height.
5. Apply any per-operation mask.
6. Place the requested block state with normal Minecraft block updates.
7. Return counts for changed, unchanged, skipped outside sandbox, skipped outside world, and skipped by mask.

This intentionally fills the gap left by WorldEdit's regular `//mask` / `//gmask`: MineAgent's sandbox cannot be disabled by the agent, and later per-operation masks must be intersected with the sandbox instead of replacing it.

Single-edit candidate block-count approval limits have been removed for sandboxed edits. The hard safety invariant is sandbox clipping plus world-height checks; large edits should still be monitored for performance and eventually moved to a cancellable per-tick execution backend.

Region edit pipeline:

- `replace`: source positions are filtered by `from_blocks`, a named mask, or both. With neither supplied, MineAgent defaults to existing non-air blocks, matching WorldEdit's safer `//replace <to>` behavior.
- `move`: source positions are snapshotted first, then allowed source positions are cleared to air, then target positions are overwritten. The move vector is `to_reference - from_reference`; player view direction is never used for MCP calls.
- `copy`: source positions are filtered by an optional source mask and stored in the session clipboard relative to the supplied reference point.
- `paste`: the optional mask is a target mask, not a source mask. It decides which existing target positions may be overwritten. `ignore_air` skips clipboard air entries.
- `stack`: source positions are snapshotted once and repeated along a strict axis direction. `source_mask` filters which source blocks are copied; `target_mask` filters which existing target positions may be overwritten.
- `undo` / `redo`: MineAgent stores WorldEdit-style before/after block snapshots for successful edit records and replays one record per model-facing tool call. History replay warns when the current world no longer matches the expected before/after state, because another player or tool may have edited those blocks.

The sandbox is always checked before any write. A named mask can narrow an edit, but it cannot make an edit write outside the sandbox.

## Agent Batch Policy

The agent may send multiple MCP tool calls in one model turn, but MineAgent validates and executes them sequentially.

- At most 16 world-edit operations are allowed per batch.
- At most 16 read-only non-capture query calls are allowed per batch.
- Query calls do not count toward the edit-operation limit.
- After every group of 1-4 world-edit operations, the batch must include one capture call before more edits or batch end.
- The required capture may be `mineagent_raycast_capture`, `mineagent_virtual_camera_capture`, `mineagent_orthographic_capture`, `mineagent_depth_capture`, and `mineagent_section_capture`.
- If the capture requirement is missing, MineAgent rejects non-query calls before any edit executes.
- If a non-query call fails, later non-query calls in the same batch are skipped; query calls may still run.
- After a successful world-changing operation, MineAgent waits for a client world/render sync barrier before running any later read-only query or capture in the same batch. This avoids stale screenshots where the server edit has completed but the client has not rendered the new blocks yet.
- Undo and redo remain one edit record per call. A batch is not a history unit.

## Reusable MCP Masks

Masks live in the current player session. They are intended for agent planning: the model can define several masks, list them, and attach one to a later operation.

Supported modes:

- `all`: every block position passes.
- `none`: no block position passes.
- `existing`: only non-air source/target positions pass.
- `air`: only air positions pass.
- `solid`: only positions whose current block state is solid pass.
- `blocks`: only listed block states pass.
- `not_blocks`: every position except the listed block states passes. This is the preferred protection tool for "do not damage glass/water/redstone/etc."
- `any_of`: logical OR over named child masks.
- `all_of`: logical AND over named child masks.
- `not`: logical NOT over exactly one named child mask.
- `invert`: optional final inversion available on every mode.

Block lists use Minecraft block-state syntax through Mojang's `BlockStateArgument`, for example `minecraft:stone` or `minecraft:oak_stairs[facing=east]`.

## In-Game Test Commands

All commands require cheat/op permission through the `//mineagent` root.

Manual command coverage is currently partial. The commands below cover anchors, boxes, ellipsoids/spheres, and cylinders. The model-facing tools for single-block set, `mineagent_python_execute`, masks, palette query, line, curve, replace, move, copy, paste, rotate, flip, stack, structure tracing, and design docs are implemented in `MineAgentToolRegistry`, but still need manual command wrappers if every tool must be tested directly in game without the agent loop.

Set an anchor:

```text
//mineagent anchor set house_origin 100,64,100
//mineagent anchor list
```

Generate a box from two corners:

```text
//mineagent gen box corners @house_origin @house_origin+4,3,4 minecraft:stone
//mineagent gen box corners 100,64,100 104,67,104 minecraft:oak_planks
```

Generate a box from an origin and signed dimensions:

```text
//mineagent gen box origin @house_origin 5 4 5 minecraft:stone
//mineagent gen box origin @house_origin -5 4 5 minecraft:glass
```

Dimension signs define direction. A size of `5` covers 5 blocks including the origin; a size of `-5` covers the origin and 4 blocks in the negative axis direction.

Generate a sphere or ellipsoid from center and radii:

```text
//mineagent gen sphere center @house_origin+8,4,0 4 4 4 minecraft:glass
//mineagent gen ellipsoid center @house_origin+8,4,0 6 3 4 minecraft:cyan_stained_glass
```

Generate an ellipsoid inscribed in a box:

```text
//mineagent gen sphere box @house_origin @house_origin+9,5,9 minecraft:glass
```

Generate a cylinder from first-cap center, height axis, height, and radius:

```text
//mineagent gen cylinder @house_origin +y 8 3.5 minecraft:stone
//mineagent gen cyl @house_origin+0,6,0 +x 12 2 minecraft:deepslate
```

Axis values: `+x`, `-x`, `+y`, `-y`, `+z`, `-z`. The center is the first cap center; height extends along the chosen axis.

Test undo/redo:

```text
//mineagent undo
//mineagent undo 3
//mineagent redo
```

Test GPU perception captures:

```text
//mineagent capture axo "100,70,100" 135 35.264 48
//mineagent capture depth "100,70,100" 135 35.264 48 768 768
//mineagent capture camera 100 72 100 45 20
//mineagent capture camera 100 72 100 45 20 1024 768 60
```

GPU color screenshots and optional depth previews are shown in the MineAgent UI. Depth commands also save metric PFM and calibration JSON; these are separate from CPU raycast channels. MineAgent overlays and vanilla targeting outlines are suppressed during capture, and temporary night-vision normalization reduces time-of-day darkness.

## Unified Shape and Model Generation

Use `mineagent_shape_generate` for boxes, spheres/ellipsoids, cylinders and the other parameterized primitives. `pos1`/`pos2` provide inclusive box or ellipsoid bounds; otherwise use `origin`, `parameters` and transforms. `refine=false` (default) samples the shared MoreScript-derived geometry at block centers; `refine=true` enables non-full fitting. `mineagent_surface_generate` builds control-point geometry. `mineagent_mesh_fit` accepts inline meshes or project-local OBJ/MTL/UV assets and optional `coloring=true`. Full schemas, examples and migration details: [mcp-mesh-tools.md](mcp-mesh-tools.md).

Manual box commands retain exact direct filling. Manual sphere/ellipsoid/cylinder commands retain their command syntax and block-center coordinate convention but now use the shared polygonal mesh occupancy engine, so boundary voxels can differ from the former analytic WorldEdit-style tests.

## Implemented MCP Tool Schemas

These are the tool names currently exposed by `MineAgentToolRegistry`.

### `mineagent_set_anchor`

```json
{
  "anchors": [
    {"name": "house_origin", "pos": "100,64,100"},
    {"name": "tower_center", "pos": "108,64,108"},
    {"name": "roof_peak", "pos": "@tower_center+0,12,0"}
  ]
}
```

`mineagent_set_anchor` can define one or many anchors in one call. Anchor names use letters, digits, and underscore; the runtime normalizes them to lowercase. `pos` accepts absolute `x,y,z` or existing `@anchor+dx,dy,dz` coordinates, never `~`.

### `mineagent_block_palette_query`

Query the bundled Minecraft block visual/geometry palette. Use this before choosing visible materials. Results are grouped as block-series packages, so related variants such as `smooth_sandstone`, `smooth_sandstone_slab`, and `smooth_sandstone_stairs` occupy one result slot.

```json
{
  "mode": "color",
  "query": "warm gray",
  "column": "",
  "limit": "8",
  "extra_columns": []
}
```

Supported modes:

- `color`: `query` may be `#rrggbb`, `r,g,b`, or a basic color phrase such as `warm gray`, `dark green`, `tan`, `beige`, `orange`, or `blue`.
- `block_id`: `query` is an exact or partial `minecraft:block_id`.
- `column`: `column` names a CSV column such as `shape_family`, `support_class`, `material_tags`, `model_category`, or `confidence`; `query` searches within that column.
- `text`: searches across the row text.

The tool returns at most 16 series packages. Default fields are limited to the representative `block_id`, `series_block_ids`, `shape_description`, `geometry_details`, average color, `face_color_summary`, and `different_faces`. Use `extra_columns` only when a specific extra CSV field is needed; available extras include `model_category`, `shape_family`, `support_class`, `average_alpha_coverage`, `tint_policy`, `material_tags`, `model_count`, `blockstate_model_ref_count`, `rotated_by_blockstate`, `model_sources`, `parent_models`, `texture_sources`, `confidence`, and `notes`.

### `mineagent_mask_define`

```json
{
  "name": "protect_water_and_glass",
  "mode": "not_blocks",
  "blocks": ["minecraft:water", "minecraft:glass"],
  "masks": [],
  "invert": false
}
```

For composed masks:

```json
{
  "name": "editable_shell",
  "mode": "all_of",
  "blocks": [],
  "masks": ["protect_water_and_glass", "existing_only"],
  "invert": false
}
```

### `mineagent_mask_list`

```json
{}
```

### `mineagent_mask_delete`

```json
{
  "name": "protect_water_and_glass"
}
```


### `mineagent_set_block`

```json
{
  "pos": "@house_origin+2,1,0",
  "block": "minecraft:polished_andesite"
}
```

Sets one block at one explicit coordinate. It is still hard-clipped to the sandbox and reports `changed`, `unchanged`, and skipped counts.

### `mineagent_python_execute`

The former WorldEdit-style expression tool is removed. Python now provides loops, functions, per-block callbacks, noise fields and calls to the shared geometry generators. See [mcp-python-api.md](mcp-python-api.md) for arguments, examples and MoreScript function coverage. Send this wrapper alone in its batch; required captures are inserted automatically between groups of up to four expanded operations.

`mineagent_set_block` also accepts `blocks=[{"pos":"0,64,0","block":"minecraft:stone"}, ...]` instead of `pos`/`block`, with at most 65,536 entries and an optional named `mask`. Duplicate positions use the final supplied state. All entries are parsed before application, NBT is rejected in bulk mode, and one history record covers that placement group.

### `mineagent_line`

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+8,4,0",
  "thickness": "0",
  "block": "minecraft:stone"
}
```

This draws a filled voxel line segment between two explicit endpoints. It follows WorldEdit's dominant-axis line rasterization, but uses MCP coordinates instead of a WorldEdit selection. `thickness` is a non-negative radius; `0` means a one-block line.

### `mineagent_curve`

```json
{
  "points": [
    "@house_origin",
    "@house_origin+4,3,0",
    "@house_origin+8,3,4",
    "@house_origin+12,0,4"
  ],
  "thickness": "1.5",
  "degree": "3",
  "block": "minecraft:stone"
}
```

This draws a filled voxel curve through at least 3 explicit points. The default interpolation degree is `3`, matching the intended WorldEdit-style cubic spline use case. Higher degree may be requested, but it can overshoot and may be reduced when there are not enough points. `thickness` is a non-negative radius; `0` means a one-block curve.

### `mineagent_replace`

Replace specific block states:

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+10,5,10",
  "from_blocks": ["minecraft:cobblestone"],
  "mask": "",
  "target_block": "minecraft:stone_bricks"
}
```

Replace through a named source mask:

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+10,5,10",
  "from_blocks": [],
  "mask": "editable_shell",
  "target_block": "minecraft:polished_andesite"
}
```

If both `from_blocks` and `mask` are supplied, MineAgent combines them with logical AND and reports a warning.

### `mineagent_move`

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+4,4,4",
  "from_reference": "@house_origin",
  "to_reference": "@house_origin+8,0,0",
  "mask": "existing_only",
  "ignore_air": true
}
```

This deletes source blocks that pass the mask and overwrites target blocks. The target region must also fit inside the sandbox or skipped target positions are reported.

### `mineagent_copy`

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+4,4,4",
  "reference": "@house_origin",
  "mask": "existing_only"
}
```

The clipboard is player-session memory only. It is not written to disk.

### `mineagent_paste`

```json
{
  "reference": "@house_origin+8,0,0",
  "mask": "air_only",
  "ignore_air": true
}
```

For paste, `mask` is evaluated against existing target positions. Use `air_only` when the model should paste only into empty space and avoid overwriting nearby work.

### `mineagent_stack`

```json
{
  "pos1": "@house_origin",
  "pos2": "@house_origin+4,4,4",
  "axis": "+x",
  "count": "3",
  "source_mask": "existing_only",
  "target_mask": "air_only"
}
```

Stack only accepts strict axis values: `+x`, `-x`, `+y`, `-y`, `+z`, `-z`. It does not use player view direction. The offset for each copy is the full size of the source box on that axis, following WorldEdit's normal cuboid stack spacing.

Mask semantics:

- `source_mask`: evaluated on blocks inside `pos1`/`pos2`; non-matching source blocks are not copied into any stack copy.
- `target_mask`: evaluated on target positions outside the source selection before overwrite; non-matching targets are preserved.
- Empty `source_mask` copies all source blocks, including air. To emulate WorldEdit `-a`, use an `existing` mask as `source_mask`.

### `mineagent_virtual_camera_capture`

```json
{"x":100.5,"y":72,"z":100.5,"yaw_degrees":45,"pitch_degrees":20,"width":512,"height":512,"fov_degrees":60,"include_depth":true,"depth_near":0,"depth_far":128}
```

One perspective color screenshot using the existing offscreen renderer, overlay suppression and temporary night-vision normalization. Width is clamped to 256..1920, height to 256..1080, FOV to 30..90. `include_depth` defaults to false. It adds an aligned depth preview PNG plus metric PFM and calibration JSON; it does not add CPU raycast block-id/XYZ channels.

### `mineagent_orthographic_capture` and `mineagent_depth_capture`

```json
{"target":"100,70,100","yaw_degrees":135,"pitch_degrees":35.264,"view_height":48,"width":1024,"height":768,"include_depth":true,"depth_near":0,"depth_far":128}
```

The six camera fields (`target`, yaw, pitch, view height, width, height) are required. `target` is an absolute or named-anchor block coordinate; its block center is the image center. Yaw 0 faces +Z and 90 faces -X; positive pitch looks down, within -90..90. View height is 0.25..4096 blocks; aspect ratio determines horizontal span. Pixel bounds are validated strictly. The camera is parallel/axonometric and has no FOV parameter or sandbox/bounding-box framing. One call selects one viewpoint; additional views are chosen freely.

`mineagent_depth_capture` always includes depth, even if `include_depth` is omitted or false. `depth_near` and `depth_far` default to 0 and 256 and require `0 <= near < far <= 65536`. They affect only preview contrast: near white, far black, invalid transparent. Raw PFM is unclamped camera-forward distance in blocks, with NaN background, not Euclidean ray distance. Transparent surfaces follow the renderer's depth-write policy.

The old `mineagent_sandbox_isometric_capture` is removed. Neither host produces automatic startup images or a fixed eight-view set. Python's nested `capture` configuration still accepts its six camera fields only; these extra channel options belong to standalone capture tools.

### `mineagent_section_capture`

```json
{"target":"100,70,100","yaw_degrees":135,"pitch_degrees":35.264,"view_height":32,"width":1024,"height":768,"region_pos1":"92,60,92","region_pos2":"108,85,108","plane_point":[100.5,70,100],"plane_normal":[1,0,0],"keep_side":"positive","cap":true,"include_depth":true,"depth_near":0,"depth_far":128}
```

Uses the same required parallel camera plus all six section fields. `region_pos1`/`region_pos2` accept absolute or anchor block coordinates and are normalized to inclusive bounds. `plane_point` and nonzero `plane_normal` are three finite world-space numbers; fractional plane coordinates are allowed. `keep_side=positive` retains `dot(position - plane_point, plane_normal) >= 0`; negative retains the opposite side. `cap=true` fills closed model cross-sections with contrasting orange faces. Camera orientation is independent of the cut plane.

Read/work limits apply even with full permission: 32,768 region blocks, 128 per axis, loaded client chunks, valid world bounds; at most 4,000,000 input vertices, 2,000,000 output vertices and 1,024 cut edges per model. Tessellation uses Fabric's public model API in groups of 256 blocks per client tick, then clips and renders a private mesh. No world blocks or player chunk meshes are changed. Meshing across ticks is not an atomic world snapshot.

This is a static architectural diagram. Fluids, entities and special block-entity rendering are omitted; translucent models are rendered opaque, with alpha below 0.1 discarded. Open caps are reported; overlapping/non-manifold geometry and texture-alpha holes can make caps approximate. Read the result's warnings before relying on the section. The ordinary camera remains available for full scene appearance. No Sodium/Iris dependency is added; those combinations remain untested.

### Capture files, results and manual commands

Color and optional depth PNGs are saved under the Minecraft run directory in `mineagent-logs/captures/` and attached to image-capable model/MCP results. The depth PNG has `.pfm` and `.json` companions. `captures.jsonl` indexes images and channel metadata. `capture_metadata` includes camera position, yaw/pitch, projection, preview range, artifact paths and section limitations; depth calibration stores the actual scene projection matrix in column-major order. `warnings` cover actionable problems, while informational details use `notes`.

```text
//mineagent capture axo "100,70,100" 135 35.264 48 1024 768
//mineagent capture depth "100,70,100" 135 35.264 48 1024 768
//mineagent capture section <the section JSON object above>
```

`parallel` and `orthographic` alias `axo`. Command pixel dimensions default to 512x512. `/mineagent` and `//mineagent` require operator/cheat permission level 2. All five capture tools satisfy the built-in post-edit review cadence and wait for the existing client synchronization barrier. External MCP cadence remains a separate host-policy gap.

Rendering details and validation: [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md).

### `mineagent_undo`

```json
{
  "steps": "1"
}
```

Undo exactly one previous MineAgent edit record in this player session. Values other than `1` are corrected to one record with a warning. The tool returns the same edit-count shape as other edit operations plus history counts.

### `mineagent_redo`

```json
{
  "steps": "1"
}
```

Redo exactly one previously undone MineAgent edit record in this player session. Values other than `1` are corrected to one record with a warning. Redo history is cleared by any new edit after an undo.

## Current Limitations

- Traditional edit tools use single block states; unified shape/mesh tools can select states through refinement and coloring. WorldEdit-style weighted/random placement patterns are not implemented yet.
- Mask support covers the high-value WorldEdit-style cases needed by agents: block inclusion/exclusion, air/existing/solid, inversion, and named composition. It does not yet include every WorldEdit expression parser feature.
- Clipboard is in-memory per player session. It is not persistent and is not yet exposed as a named clipboard library.
- History/undo exists as an in-memory per-player before/after block snapshot stack. It is not persisted to disk, replays one record per model-facing call, and warns rather than preventing conflicts when other tools or players edit the same blocks between the original edit and history replay.
- Placement currently uses normal Minecraft block updates. It is correct-first, not FAWE-style optimized.
