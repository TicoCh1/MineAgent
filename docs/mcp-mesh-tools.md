# MineAgent Mesh, Surface and Texture Tools

Updated: 2026-09-06. Implemented interfaces; live game/render validation is still required.

These three common/server-safe tools adapt the requested MoreScript capabilities into the existing MineAgent registry. They are available to both built-in providers and the external MCP host. No Axiom installation, Rust runtime, client-only color map, or dependency/version change is required.

| Tool | Input and capability |
| --- | --- |
| `mineagent_shape_generate` | `shape`, optional `parameters`: sphere, box, octahedron, cylinder, supersphere, supercylinder, capsule, tube, pyramid, icosahedron, ring, cone. |
| `mineagent_surface_generate` | `mode`, `points`: convex hull, XZ polygon surface, triangle strip/fan, bilinear, Catmull-Rom or Bezier control net, with thickness. |
| `mineagent_mesh_fit` | `model_file` OR `vertices`/`faces`: OBJ/MTL/UV or inline mesh generation, optional `coloring=true` and `refine=true`. |

Source of truth: `agent/AgentMeshTools.java`, `geometry/mesh/*`, `GeometryEditService.placeMesh`, and `AgentToolMetadata`.

## Shared Arguments

The surface and mesh tools require `origin`; shape generation requires `origin` unless using `pos1`/`pos2` bounds. Origins use absolute integer `x,y,z` or an existing named anchor such as `@origin+1,0,-2`. Player-relative `~` is rejected. Inline vertices/control points are continuous **local offsets** from that origin; fractional values are retained. Optional `translation` adds another continuous offset after rotation.

| Argument | Default | Meaning |
| --- | --- | --- |
| `scale` | `[1,1,1]` | Positive local XYZ scale. Applied before rotation. |
| `rotation` | `[0,0,0]` | Degrees in order `[yaw(Y),pitch(X),roll(Z)]`. |
| `translation` | `[0,0,0]` | Additional world-axis translation after rotation. |
| `refine` | `false` | False: one block-center occupancy sample and a single output state. True: sub-block occupancy and MoreScript-derived shape scoring. Both use the same source mesh. |
| `block` | `minecraft:stone` | Fixed output block state (including air), only with `refine=false`, `coloring=false`, and no `materials`. NBT is not supported. |
| `resolution` | `16` when refined | Only accepted with `refine=true`: 8, 16 or 32 samples per cell axis. Coarse mode reports effective resolution 1. |
| `hollow_thickness` | `0` | World-space shell thickness inside a closed mesh; 0 keeps the solid interior. This is a nearest-surface shell, not the reference UI's radial vertex contraction. |
| `variants` | `["full","slab","stairs","wall"]` | Only accepted with `refine=true`. Allowed shape categories. Additional choices: `trapdoor`, `piston`, `pane`, `daylight_detector`. |
| `materials` | Category defaults below | Object mapping category to a bare registered block ID. In refined mode properties/orientation are selected by fitting, and the material must have the requested shape category. Coarse mode permits only `full`; use `block` for an explicit state. |
| `mask` | empty | Existing named target mask, intersected with the hard edit boundary. |
| `coloring` | false for all three tools | Enable texture/material matching using the bundled palette. Enabled coloring requires a color source. |
| `shape_weight` | `0.8` | 0 favors nearest color; 1 favors retaining the geometry category. |
| `allowed_blocks` | `[]` | Optional exact block-ID whitelist for color-selected materials. |
| `uniform_color` | absent | `#RRGGBB` overriding mesh texture/material colors. |
| `preview` | false | Return up to 128 wireframe triangles and mesh/candidate metadata, with no world placement. This is structured geometry data, not a new in-game wireframe overlay. |

All tool calls, including preview calls, retain conservative counted-operation metadata. Built-in hosts still require a capture after each group of 1-4 counted calls, max 16 counted calls per batch. The existing external-MCP cross-request cadence limitation remains unchanged.

Defaults are stone, stone slab, stone stairs, iron trapdoor, piston, andesite wall, light-gray stained glass pane and daylight detector. The reference supplies 70 configurations: 1 full, 2 slabs, 24 stair shapes/orientations, 6 trapdoors, 6 extended pistons, 15 walls, 15 panes and 1 detector. Empty actual sampled shapes are omitted. Fence and hopper fitting templates are not added by this change.

## Shape Parameters

`parameters` may contain `radius` (4), `height` (6), `exponent` (2), `inner_radius` (1), `base_size` (4), `major_radius` (4), `minor_radius` (1), `top_radius` (0), `bottom_radius` (4), `segments` (16), `ring_segments` (24), `tube_segments` (12), `sides` (4). Parameters apply to the relevant shape. Box has side length `2*radius`; octahedron/icosahedron use `radius` as vertex radius. `scale` provides independent axis sizes.

Segment counts are 4-48; pyramid sides are 3-16. Shape dimensions are bounded and validated; model extents are validated again after transformation. A smaller resolution does not change the legal world block size: it only changes internal fitting accuracy.

```json
{
  "name": "mineagent_shape_generate",
  "arguments": {
    "origin": "@origin",
    "shape": "ring",
    "parameters": {"major_radius": 3, "minor_radius": 0.75},
    "refine": true,
    "variants": ["full", "slab", "stairs", "wall"],
    "materials": {"full": "minecraft:stone", "slab": "minecraft:stone_slab"},
    "resolution": 16
  }
}
```

## Control-point Modelling

- `convex_hull`: 4-256 noncoplanar points; incremental hull generation.
- `surface`: a simple ordered XZ polygon, with optional varying vertex height; concave polygons use ear clipping. Degenerate/self-intersecting cases are rejected when triangulation fails.
- `triangle_fan`, `triangle_strip`: explicit ordered surface vertices, supporting other plane orientations.
- `bilinear`, `catmull_rom`, `bezier`: `rows` and `columns` (2-16) must match the row-major control-point count. `subdivisions` (1-32, default 8) samples the surface. Bezier uses a tensor-product control net, Catmull-Rom uses clamped endpoint neighbors, and bilinear uses the piecewise control grid.
- Surface `thickness` defaults to 1, with `thickness_axis` equal to `y` (negative Y) or `normal` (negative averaged winding-dependent vertex normal). This closes the top/bottom and boundary edges. Thickness is ignored for a convex hull.

```json
{
  "name": "mineagent_surface_generate",
  "arguments": {
    "origin": "10,70,10",
    "mode": "bilinear",
    "points": [[0,0,0],[4,2,0],[0,0,3],[4,2,3]],
    "rows": 2, "columns": 2,
    "subdivisions": 4, "thickness": 1, "thickness_axis": "y",
    "refine": true,
    "variants": ["full","slab","stairs","wall"]
  }
}
```

This specifies a vertical 2:1 ramp. Actual output depends on the candidate score and grid alignment; no promise is made that every 2:1 orientation produces a particular wall/full alternation.

## Model Import and Coloring

Place assets under the **active project's** `models/` directory:

`saves/<world>/mineagent/players/<player_uuid>/projects/<project_id>/models/`

`model_file` is relative to that directory. Referenced MTL files and textures must resolve inside the same directory, including symlink resolution. Absolute paths, escapes, URLs and `~` syntax are rejected. Models directories resolving outside the active project are rejected. No arbitrary download/import mechanism is exposed.

OBJ positive/negative vertex and UV indices are supported. Convex planar polygons are triangulated; concave or nonplanar OBJ polygons must be triangulated before import. MTL supports diffuse `Kd` and plain `map_Kd`; texture-transform option syntax is rejected rather than silently misinterpreted. UV textures use bilinear sampling and wrap; transparent textures are treated as RGB color data, not holes in mesh geometry. Normals/groups/smoothing do not change occupancy.

```json
{
  "name": "mineagent_mesh_fit",
  "arguments": {
    "origin": "@origin",
    "model_file": "statue/statue.obj",
    "coloring": true,
    "scale": [0.5,0.5,0.5],
    "shape_weight": 0.85,
    "refine": true,
    "variants": ["full","slab","stairs","wall"],
    "resolution": 16
  }
}
```

Inline input uses zero-based triangle index triples in `faces`, continuous local XYZ triples in `vertices`, and optionally one `#RRGGBB` per triangle in `face_colors`. `model_file` and inline input are mutually exclusive. Solid fitting rejects degenerate triangles and non-manifold/open edges after welding coincident seams; generate a thick surface first for open geometry. This topology check does not establish that arbitrary imported meshes are free of self-intersections.

Color matching and `mineagent_block_palette_query` now share the same Oklab implementation (`palette/Oklab.java`). Both reuse MineAgent's bundled catalog, rather than the Axiom color map or MoreScript's client particle-texture extraction. It searches compatible shape categories and compares retaining that shape against a nearest full-block color, weighted by fill ratio and `shape_weight`. This is a local heuristic, not joint global color/shape optimization or rendered-view semantic ranking.

## Execution, History and Limits

- Inputs, asset reads, candidate masks, fitting, and final material selection complete before mesh world writes begin. Validation, sample/time-budget or palette errors leave the mesh unapplied.
- Mesh world-space AABBs are clipped before fitting. Reported pre-skipped counts refer to **bounding-box cells**, not exact discarded mesh occupancy. Unselected/air mesh cells are left unchanged; imports do not clear an entire target box.
- All writes use the registry's server-thread context, the active main/prototype boundary, world bounds and optional target mask. One call creates at most one edit record. Existing structure-impact metadata and yellow affected-bound handling are reused.
- Final snapshots for planned positions are captured after placement so immediate neighbor changes to earlier planned cells are represented. Normal Minecraft updates remain enabled. Reports warn when requested states differ after placement/masking/updates; future ticks/redstone can still change functional or connected states.
- Built-in query/capture synchronization and capture cadence are inherited through world-changing tool metadata. No provider adapter bypass is introduced.
- Coarse mode uses one sample per cell and a 262,144-cell traversal budget. Thin features/shells that do not cover a cell center may disappear; use refinement for these. Refined mode retains the sample limit below. Both modes finish computation before placement.
- Limits: 8,192 mesh vertices, 16,384 triangles, 256 modelling points, 8,388,608 occupancy samples after clipping, and approximately 8 seconds of synchronous fitting time. Large operations must be split. This budget bounds the current synchronous server work; it is not a per-tick asynchronous scheduler.
- Asset limits: 8 MiB per source/texture file, 32 MiB aggregate read budget, 4,194,304 pixels per texture and 8,388,608 decoded pixels overall. These are limits, not claims of tested performance at each maximum.
- Preview returns requested, un-clipped wireframe coordinates and candidate metadata only. A subsequent real call still checks clipping, masks, sample budgets and placement behavior.

## Provenance and Validation

The shape formulas and fitting/color decision rules are attributed to TangciSC/MoreScript under GPL-3.0-or-later, used under GPLv3 for MineAgent. See the mod's `THIRD_PARTY_NOTICES.md` and bundled `licenses/MoreScript-LICENSE.txt`. Reference files are read-only.

Regression coverage includes shape bounds, rotated/scaled coordinates, volume parity and shells, torus holes, convex/concave modelling, control nets, exact full/slab fitting, clipped fitting ranges, bounded work, invalid inputs, OBJ/MTL and negative indices, Oklab reference vectors, asset path rejection, real vanilla template construction, palette filtering, and registration/batch metadata. Live game placement, actual 2:1 visual quality, neighbor updates across the sandbox boundary, and capture/provider integration still require a Minecraft session.

Previous validation before consolidation (2026-09-05): `check build --offline` passed on Java 21 with 244 regression checks. The default sphere and a 2:1 ramp were fitted against actual vanilla shape masks within the runtime budget; both selected non-full boundary shapes. This validates algorithm execution, not rendered game appearance. Both remapped binary and sources JARs contain the MoreScript license and third-party notices.

## Consolidation and Migration (2026-09-06)

The registry now has 41 shared tools and one host-only plan tool, including Python execution, its snapshot query, GPU depth and section captures. Retired names are removed from registration, metadata and handlers; they are not hidden aliases.

| Retired tools | Unified call |
| --- | --- |
| `mineagent_box_corners`, `mineagent_box_origin` | `mineagent_shape_generate`, `shape="box"`. Use inclusive `pos1`/`pos2` or a continuous centered primitive and scale. |
| `mineagent_ellipsoid_center`, `mineagent_ellipsoid_box` | `mineagent_shape_generate`, `shape="sphere"`, with independent axis scale or inclusive `pos1`/`pos2`. |
| `mineagent_cylinder` | `mineagent_shape_generate`, `shape="cylinder"`, with radius, height and rotation. |
| `mineagent_model_import`, `mineagent_mesh_texture` | `mineagent_mesh_fit`, with `model_file` and optional `coloring=true`. |

Bounds are supported only for box/sphere and are mutually exclusive with origin, parameters and transforms. Opposite corners may be reversed. Integer bounds include both end cells, including a one-block box. For example:

```json
{"name":"mineagent_shape_generate","arguments":{"shape":"box","pos1":"10,70,10","pos2":"14,72,16","block":"minecraft:stone","refine":false}}
```

This fills exactly 5 x 3 x 7 cells before sandbox clipping/masking. With origin-based input, box side length is `2*radius`; its center lies at origin plus translation. To replace signed sizes, compute the inclusive opposite corner as `origin + sign(size)*(abs(size)-1)` and use bounds.

```json
{"name":"mineagent_shape_generate","arguments":{"shape":"sphere","origin":"@origin","parameters":{"radius":3},"scale":[1,2,1],"refine":true,"resolution":16}}
```

This uses the same continuous sphere/ellipsoid source as coarse mode and enables partial blocks. Coarse and refined modes intentionally use different occupancy decisions (center inclusion versus shape scoring), so changing `refine` can change which boundary cells are selected. There is no fallback to the removed analytic ellipsoid/cylinder algorithms. Existing manual ellipsoid/cylinder commands also use the shared coarse mesh engine; their boundary output may differ from older versions. Exact box filling remains a useful low-level/manual optimization.

`resolution`/`variants` require `refine=true`. `block` cannot be combined with refinement, coloring or materials. Color-only options (`shape_weight`, `allowed_blocks`, `uniform_color`) require `coloring=true`. OBJ and inline inputs cannot be combined. Invalid combinations fail before world writes.

## Palette Provenance

Before this consolidation, palette queries used RGB distance over the bundled CSV; mesh coloring already used Oklab. Queries now use Oklab too, plus a 0.025 construction-priority penalty per category tier. Scores therefore have a different scale. The tool reports `palette_source`, `color_metric`, and explanatory `notes`.

MoreScript's `tools/shared/BlockColorPalette.java` reads the active client's **particle texture**, averages RGB pixels with alpha >=128 (first square animation frame), converts to Oklab, and associates eligible full-block base colors with slab/stair/wall families. This can reflect active resource packs, but it is not multi-face or multi-view rendered appearance ranking. MineAgent retains its bundled per-face color, geometry and family metadata rather than replacing it with that narrower runtime source. Resource-pack adaptation and rendered appearance scoring are still unimplemented; Oklab improves the distance metric, not the fidelity of the underlying sampled colors.

Validation after consolidation (2026-09-06): `check build --offline` passed on the fixed Java 21 stack with **277 regression checks**. Coverage includes exact one-cell/nonuniform boxes, coarse/refined sampling, 2:1 ramp mode switching, registration removal/count/uniqueness, input conflicts, shared Oklab query scoring, and existing geometry/asset checks. No live Minecraft visual/neighbor-update validation was performed.


## Python access

The three registered mesh tools are also callable through `mc.shape`/`box`/`sphere`/`ellipsoid`/`cylinder`, `mc.surface`, and `mc.mesh`/`model_import` in `mineagent_python_execute`. They share these schemas and algorithms, including `refine` and coloring. See [mcp-python-api.md](mcp-python-api.md) for the exclusive-wrapper batch contract and complete scripting API.
