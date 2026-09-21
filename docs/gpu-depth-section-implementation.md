# GPU depth and architectural section capture

Implemented for the fixed Minecraft 1.21.10 / Fabric / Mojang-mapping stack. No Sodium, Iris or other new mod dependency is required. The existing normal offscreen camera/lighting isolation remains the color-capture path.

## Public interface

- `mineagent_depth_capture`: one explicit parallel/axonometric camera, always includes depth.
- `mineagent_section_capture`: explicit parallel camera plus independent read-region bounds and cut plane. Optional depth.
- Existing virtual and parallel camera tools: optional `include_depth`, `depth_near`, `depth_far`.
- Operator commands: `//mineagent capture depth "x,y,z" yaw pitch view_height [width height]`; `//mineagent capture section <JSON>` accepts the section tool's object. `/mineagent` aliases retain permission level 2.
- Existing built-in batch capture cadence and post-edit client synchronization apply to both new tools. They are read-only captures, not edits, counted operations, or ordinary query calls. External MCP hosts retain their existing cadence policy.

The README has a complete section JSON example. Camera framing never derives from the read region or sandbox. The region is a bounded input to private tessellation (32,768 blocks, 128 per axis). Full permission does not remove capture work budgets. Unloaded chunks and invalid world bounds fail explicitly.

## Depth path

Minecraft clears scene depth before drawing the player's hand. A narrowly scoped capture hook observes the actual scene projection passed to `LevelRenderer.renderLevel` and packs the private target's depth before that clear. It is inactive outside MineAgent captures; the normal clear still runs.

A fullscreen private render pass uses `floatBitsToUint` to preserve the depth texture's float bits in RGBA8. This avoids relying on 1.21.10's generic depth-texture-to-buffer path, which attaches its source as a color texture in the OpenGL backend. It also avoids vanilla `Screenshot`'s forced opaque alpha, which would destroy the fourth packed byte. A fenced RGBA readback copies all bytes. CPU conversion runs on the IO executor and unprojects each pixel with the inverse of the observed projection matrix.

Outputs:

- Color PNG and aligned depth preview PNG, attached to MCP/provider/UI image results.
- Single-channel `Pf` PFM, little-endian float32, bottom row first; units are blocks along the camera forward axis, not Euclidean ray length.
- Calibration JSON including projection, camera position/angles, preview range, data semantics and file paths. Matrix arrays use column-major order.
- `captures.jsonl` indexes PNGs and channel artifact metadata under the existing runtime capture directory.

Background/invalid samples are NaN in PFM and transparent in the preview. Preview range is fixed by the caller (default 0–256), with near white and far black; it never clamps raw depth. An orthographic camera can contain geometry behind its nominal camera position, so signed depths are retained. RGB and depth are read from the same render, but translucent surfaces follow the active renderer's depth-write policy rather than optical transparency.

## Section path

The section uses its own mesh, matrix uniform, color/depth target, and shader pipeline. It never calls a world-edit method, changes block states, replaces player chunk meshes, or installs a global clipping shader. Geometry compilation runs in groups of 256 blocks per client tick; final drawing remains on the render thread. Disconnect cancels pending section jobs and frees private resources.

`FabricBlockModelRenderer.render` is the public model-tessellation entry point. It uses the active Fabric renderer provider and supports `emitQuads` models/multiple layers. Culling against neighboring blocks is disabled for this private mesh so faces missing from the player's chunk mesh are available. GPU backface culling is also disabled for the section pipeline. Both measures are necessary: disabling GPU backface culling alone cannot reconstruct omitted neighbor faces.

Every emitted quad is clipped against `dot(position - plane_point, plane_normal) >= 0` after applying `keep_side`. Positions and attributes are interpolated at intersections. Coordinate arithmetic is relative to the read-region origin to retain precision far from world zero. Caps use per-block planar even-odd filling; horizontal slabs preserve concave outlines and holes. Orange cap vertices bypass atlas sampling. Open boundaries are reported instead of inventing a solid cap. Caps deliberately do not merge materials across blocks.

Budgets: 4,000,000 input vertices, 2,000,000 output vertices, 1,024 cut edges per model. Exceeding budgets fails the capture. These are rendering-work limits, not edit boundaries.

## Limits and remaining integration verification

- Static block models are included, including model geometry for slabs, stairs, fences and trapdoors. Fluids, entities and special block-entity renderers are not included. Counts/warnings cover omitted fluid and special-renderer blocks; entity exclusion is explicit in metadata and tool descriptions.
- Alpha below 0.1 is discarded. Remaining section fragments are opaque, with translucent-model counts reported. This is an architectural section convention, not a reproduction of glass/water optics.
- Caps operate on polygon geometry, not alpha-texture holes. Overlapping or non-manifold model elements can produce approximate caps. No claim of CAD-solid boolean correctness is made for arbitrary resource-pack models.
- Section model colors and directional/AO shading are used without time-dependent lightmap sampling, fog, entities, postprocessing or shader-pack effects. The existing ordinary color camera remains available for scene appearance.
- Meshing spans ticks. Moving/edited blocks can change during a capture; it is not an atomic world snapshot. No player/world freeze is imposed.
- GPU target isolation is tested, but extra rendering/meshing still consumes CPU/GPU. Readback conversion and file encoding run in the background; no zero-frame-cost guarantee.
- The hardware smoke test covers native private passes and depth packing, not a running Fabric world or every renderer mod. In-game model appearance and combinations with Sodium/Iris/shader packs still need integration testing. A renderer that bypasses the expected scene hook fails depth capture explicitly; shader packs with independently managed depth may require an adapter.
- Both endpoints need the updated mod because the capture request/result codecs now carry options/metadata JSON. The project version remains fixed at 1.0.0 as instructed.

## Reference study and licensing

These are architectural references, not copied source files. Names in MineAgent source use Mojang mappings.

- [Litematica 1.21.10 schematic model renderer](https://github.com/sakura-ryoko/litematica/blob/LTS/1.21.10/src/main/java/fi/dy/masa/litematica/render/schematic/BlockModelRendererSchematic.java): render-layer boundary visibility and restoring faces normally omitted by neighbor culling. Its LGPL-3.0 license was inspected. MineAgent implements independent plane clipping/cap filling instead of porting its renderer.
- [ReplayMod](https://github.com/ReplayMod/ReplayMod): offscreen/depth capture behavior, absolute-depth conversion, and version-specific depth readback corrections; GPL-3.0 license inspected. MineAgent uses actual inverse projection for both parallel and perspective cameras and a separate packing pass, without copying the ReplayMod implementation.
- [Sodium public API](https://github.com/CaffeineMC/sodium/tree/dev/common/src/api/java/net/caffeinemc/mods/sodium/api): no ready public standalone depth/region-cutaway capture API was found. It is not a mandatory dependency. The existing Fabric rendering API provides the model entry point needed here; no private Sodium renderer classes are imported.
- Fabric API source documentation for `FabricBlockModelRenderer`, `FabricBlockStateModel`, and `BlockVertexConsumerProvider`, inspected at the project's resolved versions.

## Validation

- `gradlew regressionTest`: shared capture schema, work budgets, metadata/cadence classification, request cloning, perspective/orthographic metric depth, background handling, clipping, concave caps, holes, and open surfaces, plus existing project regression checks.
- `gradlew captureGpuTest`: opt-in invisible GLFW window with a real OpenGL context, independent of game worlds. Checks GPU color/depth at known surfaces, invalid background, both projections, untouched sentinel target color/depth, OpenGL errors, and capture-injection targets against actual 1.21.10 bytecode. Not forced on headless CI.
- `gradlew build`: both source sets, regression checks and remapped production artifact.

Validation result (2026-09-07): `build captureGpuTest --offline` succeeded with Java 21.0.11. The shared suite passed 363 checks; the GPU/bytecode suite passed 12 checks on an NVIDIA GeForce RTX 5070 Ti Laptop GPU. The remapped JAR contains both channel implementations and all four shaders. No running-world or Sodium/Iris combination test was performed.

## Development client startup (2026-09-07)

Started with `JAVA_HOME=C:/Program Files/Microsoft/jdk-21.0.11.10-hotspot` and `gradlew.bat runClient --offline`. The development run directory is `mineagent-1.21.10/run/`; startup logs are in `run/logs/latest.log` (overwritten by subsequent launches). Logs confirmed Minecraft 1.21.10 / Fabric Loader 0.19.2, MineAgent 1.0.0 initialization, Indigo renderer registration, and resource/audio initialization. The existing test mods included WorldEdit 7.4.0-beta-01+ae062ca. No Sodium or Iris was loaded. Development-session Realms authorization messages did not prevent client startup.

Startup is verified separately from in-world capture execution. The client was left running for manual tests; no world was opened or edited by the assistant during the launch request. Camera framing, model caps, PNG/PFM output and player-view isolation during an actual world capture remain to be checked.
