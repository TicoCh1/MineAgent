# Python Modelling API

Updated 2026-09-06. `mineagent_python_execute` replaces the retired `mineagent_gen` expression tool. MoreScript's scripting functions are rewritten in Python; no Lua interpreter, LuaJ, Axiom binary, or native noise library is loaded. Existing mesh generation remains in MineAgent's shared Java implementation and is callable from Python through the registered tools.

## Runtime and tool arguments

CPython 3.10 or newer must be installed on the machine running the Minecraft server. Selection order: JVM property `-Dmineagent.python=<executable>`, environment variable `MINEAGENT_PYTHON`, the user's `miniforge3` installation, then `python` on Windows / `python3` elsewhere. The executable is launched directly without a shell. For example, configure `MINEAGENT_PYTHON` with the path to your Python executable. Python packages are not bundled or downloaded automatically.

| Field | Meaning |
| --- | --- |
| `code` | Required Python source, 1–65,536 characters. |
| `mode` | `once` (default), or `per_block`. The latter calls `generate(x,y,z)` for each snapshot cell; return a block-state string or `None`. |
| `read_bounds` | Optional `{ "pos1": "x,y,z", "pos2": "x,y,z" }`, inclusive, at most 32,768 loaded cells. Required for `per_block`. |
| `preview` | Default `false`. `true` returns a validated operation plan without edits/captures. It does not test world-dependent placement or run mesh fitting. |
| `capture` | Required when the plan actually edits: `{target,yaw_degrees,pitch_degrees,view_height,width,height}`. Defines one parallel/axonometric camera, reused at each synchronized capture checkpoint. Target is an absolute or named-anchor block coordinate; no implicit sandbox framing or fixed view set. |
| `seed` | Random-module seed, default 0; signed 32-bit integer. Noise functions also take their own explicit seed. |
| `points` | Up to 256 continuous XYZ arrays, made available as `gizmo_points`; `gizmo_count` is their length. |
| `modules` | Up to 16 `{name,code}` entries. Names are unique simple identifiers. Total source, including the main program, is at most 131,072 characters. |

The code supports functions, loops, comprehensions, containers, conditionals, assertions, arithmetic, strings, `math`, and a limited `random` API. `include("module_name")` executes supplied source once in the shared script namespace; `include("*")` loads supplied modules in sorted order. This replaces MoreScript's filesystem-backed Lua `import` function. Python `import` statements support only `math` and `random`; aliases are supported for `from math/random import ...`.

Use `print(api_help())` for the complete callable signature map, or `print(api_help("getFBMNoise"))` for one function. API discovery works without `read_bounds` and produces no edit operations. Both snake_case and MoreScript camelCase function names are global. World and geometry methods are also available on `mc` using snake_case. `mc` does not expose internal runtime data.

## Execution and edit contract

1. Call `mineagent_python_execute` **alone** in a model batch. The wrapper cannot be combined with other calls or nested inside a Python plan.
2. The registered read tool `mineagent_python_snapshot` captures the catalog, palette, anchors, player context, active edit bounds, and optional world cells on the server thread. Pending world updates must cross the client sync barrier before the snapshot is taken.
3. A fresh Python process computes a data-only plan. Python receives no Minecraft objects. Code/compilation/resource-budget errors apply no script edits.
4. Java validates the plan, then executes its registered tools sequentially. At most 16 operations are allowed. One synchronized orthographic capture using the explicit `capture` object is inserted after every group of four operations and after any final group of one to three. A missing or invalid camera rejects the edit plan before execution. Capture failure stops later non-query operations. Preview and query-only scripts need no camera.
5. Consecutive `set_block` calls coalesce into one bulk `mineagent_set_block` operation. Duplicate positions in that group use the last state. A script may stage at most 65,536 unique positions, including positions that will be clipped. A queued geometry operation ends the current placement group.
6. Every underlying edit obeys world limits and the active permission mode and has its own history record. `full` disables sandbox clipping; other modes enforce the sandbox. Bulk target masks are supported by the registered tool; mesh API masks retain their existing meaning. A later tool failure can leave earlier operations applied; the wrapper reports each nested result and does not claim transaction rollback. Undo remains one edit record at a time.

The result includes `stdout`, `warnings`, `python_version`, `planned_operations`, `preview`, and either the preview `operations` or execution `results`. Capture image attachments are forwarded to the host. World clipping, mask skips and neighbor-state corrections are reported in nested edit results.

Worker limits: 512 MiB process memory, 2,000,000 Python line-trace events / approximately 10 seconds of computation, and a Java watchdog of 20 seconds. The trace budget includes API implementation work, so expensive noises may require smaller regions. Printed output is limited to 16,384 characters, and worker output to 8 MiB. Windows uses a process Job Object memory limit; POSIX uses resource limits. The restricted AST/API surface rejects OS/file/network access, arbitrary imports, private attributes, attribute writes, class definitions, decorators, `eval`, and user `exec`. This is a restricted modelling runtime, not a general Python shell or a claim of independently audited hostile-code containment. Only the configured executable and bundled bootstrap receive ordinary process privileges.

## Coordinates and block data

- Block positions are absolute integer tuples/lists, `"x,y,z"`, or `"@anchor+dx,dy,dz"`. Player-relative `~` is rejected at coordinate parsing boundaries; Python's bitwise `~` operator is valid code. Mesh vertices and control points may be fractional local offsets.
- `blocks.stone` / `blocks["stone"]` is `"minecraft:stone"`. Other namespaces use dictionary indexing, such as `blocks["example:stone"]`. Use registered namespaced block-state strings; numeric raw state IDs and NBT are not accepted by Python placement.
- In sandbox-enabled modes, `sandbox` contains `min` and `max` XYZ arrays for the active edit boundary, including a prototype sandbox when active. `is_selected` tests that boundary. In `full` mode, `sandbox` has `unrestricted: true` and no `min`/`max`; `is_selected` accepts any coordinate. World read snapshots and operation budgets remain bounded.
- `player_x`, `player_y`, `player_z`, `player_yaw`, `player_pitch`, and `activeBlockState` are captured values. `gizmo_points` comes from tool arguments, not an interactive Lua GUI. In `per_block`, `x`, `y`, `z`, and zero-based `index` are updated for each callback. Traversal is X outermost, Z next, Y innermost.
- World reads use the explicit snapshot plus earlier staged in-bounds block assignments. Missing positions raise an error rather than silently returning air. Once a geometry/region/history operation is queued, subsequent world-dependent reads require a new Python invocation with a fresh snapshot. Lighting and heightmaps require a fresh snapshot after any staged edit.
- Reads may inspect loaded cells outside the sandbox, like existing MineAgent query tools. Writes obey the active permission mode and world bounds. Connected-component traversal stops at the snapshot edge and reports possible truncation.

## Geometry functions

The [mesh API](mcp-mesh-tools.md) defines supported shape parameters, material categories, transforms, surface modes, asset paths, limits and fitting behavior. Python uses the same parameters; booleans are `True`/`False`.

| Python API | Registered backend |
| --- | --- |
| `mc.shape(shape, origin=None, **options)` | `mineagent_shape_generate`; all 12 shape types. |
| `mc.box(pos1, pos2, **options)` | Inclusive box bounds. |
| `mc.sphere(origin, radius, **options)` | Sphere with local radius. |
| `mc.ellipsoid(origin, radii, **options)` | Unit sphere with XYZ scaling. |
| `mc.cylinder(origin, radius, height, **options)` | Cylinder mesh. |
| `mc.surface(origin, mode, points, **options)` | `mineagent_surface_generate`; control-point hulls, polygons, strip/fan, bilinear, Catmull–Rom and Bézier surfaces. |
| `mc.mesh(origin, **options)` | `mineagent_mesh_fit`; inline `vertices`/`faces` or project-local `model_file`. |
| `mc.model_import(origin, model_file, **options)` | OBJ/MTL/UV import through the same mesh tool. |
| `mc.line(pos1, pos2, block, thickness=0)` | `mineagent_line`. |
| `mc.curve(points, block, thickness=0, degree=3)` | `mineagent_curve`. |
| `mc.set_block(pos, state)` or `mc.set_block(x,y,z,state)` | Coalesced bulk `mineagent_set_block`. |
| `mc.tool(name, **arguments)` | Registered `replace`, `move`, `copy`, `paste`, `stack`, `rotate`, `flip`, `undo`, or `redo`. Supply that tool's JSON argument names/types. |

`refine=False` is the default. Use `refine=True` for MoreScript-derived non-full block fitting; only then supply `resolution` or `variants`. Use `block` only for coarse generation without coloring. Texture/color matching uses `coloring=True`; balance geometry and color with `shape_weight`. Shape options are forwarded to the shared generator, not reimplemented in each Python wrapper.

```python
# One plan with two operations; the runtime inserts the final capture.
mc.box("@origin", "@origin+7,2,7", block=blocks.stone)
mc.sphere("@origin+4,6,4", 3, refine=True,
          materials={"full": "minecraft:stone_bricks",
                     "slab": "minecraft:stone_brick_slab",
                     "stairs": "minecraft:stone_brick_stairs",
                     "wall": "minecraft:stone_brick_wall"})
```

```json
{
  "mode": "per_block",
  "read_bounds": {"pos1": "0,64,0", "pos2": "8,72,8"},
  "code": "def generate(x,y,z):\n    if (x-4)**2+(y-68)**2+(z-4)**2 <= 16:\n        return blocks.stone\n    return None"
}
```

## MoreScript function coverage

The reference's 68 domain function names are available as Python functions (camelCase aliases included). `print`, module import, and context globals are handled separately as described above. Lua syntax itself is not translated automatically.

| Category | Original names, also available in Python |
| --- | --- |
| Block reads/writes and states | `getBlock`, `getBlockState`, `setBlock`, `withBlockProperty`, `withBlockProperties`, `getBlockProperty`, `getBlockProperties`, `listBlockProperties` |
| World/context queries | `getHighestBlockYAt`, `isSolid`, `isBlockTagged`, `isSelected`, `getNeighbors`, `inferStairState`, `getConnectedBlocks` |
| Palette | `getBlockRGB`, `findClosestBlockToRGB` |
| Lighting | `getLightLevel`, `getBlockLightLevel`, `getSkyLightLevel` |
| Editing | `closeGaps`, `openGaps`, `floodFill` |
| Math | `lerp`, `lerp3`, `map` (`map_value` in snake_case), `clamp`, `degToRad`, `radToDeg`, `sinDeg`, `cosDeg`, `atan2Deg` |
| Rotation | `rotateX`, `rotateY`, `rotateZ`, `rotate`, `lookVector` |
| Distance | `distance`, `distanceSquared`, `manhattanDistance`, `chebyshevDistance`, `horizontalDistance`, `horizontalDistanceSquared` |
| Color conversion | `rgb`, `unpackRGB`, `rgbToHSL`, `hslToRGB`, `rgbToHSV`, `hsvToRGB` |
| Basic/fractal noise | `getPerlinNoise`, `getSimplexNoise`, `getWhiteNoise`, `getFBMNoise`, `getTurbulenceNoise`, `getRidgeNoise`, `getDomainWarpNoise`, `getCurlNoise` |
| Cellular noise | `getWorleyNoise`, `getVoronoiEdgeNoise`, `getVoronoiEdgeJitter` |
| Spectral noise | `getGaborNoise`, `getWaveletNoise`, `getBlueNoise`, `getLatticeConvolutionNoise`, `getPhasorNoise`, `getPinkNoise` |
| Aggregate noise substitutes | `getMetaballNoise`, `getSplatterNoise` |

Common signatures:

```python
get_block(x,y,z)                         # bare namespaced block ID
get_block_state(x,y,z)                   # full state string
with_block_property(state,"facing=east")
with_block_properties(state,{"type":"top"})
get_block_properties(x,y,z)             # current state property dictionary
list_block_properties(state)            # allowed values by property
get_neighbors(x,y,z,include_vertical=False) # n/s/e/w/ne/nw/se/sw, plus u/d
get_connected_blocks(x,y,z,block=None)   # six-connected coordinate tuples
flood_fill(x,y,z,block)                  # fill bounded connected component
close_gaps(x1,y1,z1,x2,y2,z2,iterations)
open_gaps(x1,y1,z1,x2,y2,z2,iterations)  # 0..16 iterations
find_closest_block_to_rgb(rgb_value,flags=0,index=1) # index 1..16
get_fbm_noise(x,y,z,seed,noise_type=1,octaves=4,persistence=.5,lacunarity=2)
get_curl_noise(x,y,z,seed,noise_type=1,frequency=1)   # XYZ tuple
```

## Compatibility differences and known gaps

- Open-source noise calculations are Python ports of MoreScript's Rust sources. They preserve the formulas and seeded hashing; Python double precision and lack of Rust fused/f32 arithmetic mean bit-for-bit equality is not promised. No native Rust speed is claimed. `noise_type` is 0=Perlin, 1=Simplex, 2=White, 3=Worley. Octaves are clamped to 1–12, phasor count to 1–20, lattice kernel radius to `(0,4]` and count to 1–32. These are explicit modelling budgets.
- MoreScript calls closed Axiom classes for Metaball and Splatter. MineAgent supplies seeded compact-support field implementations and returns an actionable compatibility warning when either is used. They are not claimed to reproduce Axiom's output.
- `findClosestBlockToRGB` uses MineAgent's bundled palette and shared Oklab formula. It does **not** import Axiom's CIE Lab `BlockColourMap`, dynamically render texture packs, or classify material quality from multiple views. Unsupported nonzero Axiom flag masks raise an error. `getBlockRGB` returns `None` when a registered block has no bundled color.
- `inferStairState` preserves MoreScript's neighbor heuristic; it is not a complete vanilla stair connection solver. Normal Minecraft neighbor updates may change the state after placement. `isSolid` tests full collision shape, and all allowed states/tags come from the server registry snapshot.
- Invalid state properties raise errors instead of silently retaining the original state. Arrays and callback indices use Python's zero-based convention. The original `$once$` marker is replaced by `once`/`per_block` modes and ordinary Python initialization.
- The Python API is not Blender/CAD Python: no NumPy, arbitrary pip packages, files, network, client GUI or unrestricted subprocess access. OBJ assets remain confined to the active project's models directory through the existing registered mesh tool.
- Full blocks, slabs, stairs, walls and the existing opt-in thin/functional fitting categories are supported by the shared engine. Fence/hopper templates and automatic visual material semantics remain separate gaps; exposing the generator in Python does not add those templates.

Source attribution and GPL notices: `mineagent-1.21.10/THIRD_PARTY_NOTICES.md`. The bundled resources `noise.py` and `api.py` identify their adapted upstream sources. Tests launch real CPython processes with deterministic world fixtures and validate plans, helper behavior, prohibited access and resource limits. Live Minecraft screenshots, neighbor behavior and multiplayer interaction still require in-game validation.
