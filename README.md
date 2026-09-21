# MineAgent

MineAgent is a Fabric mod for Minecraft 1.21.10 that experiments with agentic assisted building. It combines a WorldEdit-style sandbox/edit core with model-driven planning, visual feedback, block palette search, project design docs, structure tracing, and local MCP-compatible tool access.

## Current Highlights

- Sandbox permission modes: strict, manual-expand, auto-expand-through-air, and explicit full access. Full mode disables the sandbox and spatial edit limits without requiring a selection; world limits and operation budgets still apply.
- Local browser Web UI launched from `//mineagent web` (alias `//mineagent host`), with per-player projects, continuation state, provider configuration, run control, and global/project sandbox configuration.
- Built-in OpenAI/Claude host loop with Codex-style visible progress planning and provider-hosted web search when supported.
- External local HTTP MCP endpoint for hosts such as Codex.
- Geometry and region tools: boxes, ellipsoids, cylinders, lines, curves, replace, move, copy, paste, stack, rotate, flip, undo, redo, and procedural Python generation via `mineagent_python_execute`.
- MoreScript-derived mesh tools: `mineagent_shape_generate`, `mineagent_surface_generate`, and `mineagent_mesh_fit`. All use `refine=false` for coarse block-center generation or `refine=true` for bounded non-full-block fitting, control nets, project-local OBJ/MTL textures and Oklab material matching without requiring Axiom or Rust. See `THIRD_PARTY_NOTICES.md` for attribution.
- Python modelling: loops/functions, MoreScript block/math/color/noise helpers rewritten in Python, and callable geometry APIs. Requires CPython 3.10+ on the server machine (`MINEAGENT_PYTHON` or auto-detected Miniforge/PATH). Use `print(api_help())` for signatures. Scripts produce bounded registered-tool plans with synchronized captures using explicitly supplied `capture` camera parameters; the old expression tool is removed.
- Perception tools: raycast channels, virtual/parallel cameras, aligned GPU depth (PNG + metric PFM + calibration JSON), and private-mesh architectural sections with arbitrary cut planes. No fixed view count, startup captures or sandbox-based framing. Uses the existing Fabric rendering API; no Sodium dependency is required.
- Structure/design tools for component tracing, design docs, reference features/images, sequence optimization, and bbox similarity checks.

## Basic Use

```text
//mineagent                         # Start the local MCP host
//mineagent web                     # Start the browser host (alias: host)
//mineagent permission full
//mineagent capture axo "100,70,100" 135 35.264 48 1024 768
//mineagent capture depth "100,70,100" 135 35.264 48 1024 768
//mineagent tool
//mineagent agent start <build task>
//mineagent agent mcp start
```

The built-in host uses configured provider credentials or environment variables. The external MCP endpoint exposes MineAgent's local world tools/resources to an MCP-capable host while respecting the selected permission mode. All commands, including the single-slash `/mineagent` alias, require cheat/operator permission level 2. `/mineagent permission strict` restores sandbox enforcement.

The MCP camera tool `mineagent_orthographic_capture` takes:

```json
{"target":"100,70,100","yaw_degrees":135,"pitch_degrees":35.264,"view_height":48,"width":1024,"height":768}
```

`target` accepts absolute `x,y,z` or `@anchor+dx,dy,dz`; its block center is centered in the image. Quote this coordinate string in in-game commands. Yaw 0 looks toward +Z, 90 toward -X; positive pitch looks downward. `view_height` is the vertical world span, with horizontal span derived only from image aspect ratio. Each call returns one color image, plus an aligned depth preview when `include_depth=true`. In-game aliases `capture orthographic`, `capture parallel`, and `capture axo` share these parameters (pixel dimensions default to 512 by 512). The former sandbox isometric tool/command is removed. For Python edits, supply the same object as the `capture` argument; `preview=true` needs no camera.

## GPU Depth and Sections

`mineagent_depth_capture` takes the same explicit parallel-camera parameters and always includes depth. Both `mineagent_virtual_camera_capture` and `mineagent_orthographic_capture` also accept `include_depth`, `depth_near` (default 0), and `depth_far` (default 256). Near/far control only the preview range. Raw PFM values are camera-forward distance in blocks, not ray length; background is NaN. Metadata records the actual scene projection. Transparency follows the scene renderer's depth-write behavior.

`mineagent_section_capture` adds a read region and independent world-space plane:

```json
{"target":"100,70,100","yaw_degrees":135,"pitch_degrees":35.264,"view_height":32,"width":1024,"height":768,"region_pos1":"92,60,92","region_pos2":"108,85,108","plane_point":[100.5,70,100],"plane_normal":[1,0,0],"keep_side":"positive","cap":true,"include_depth":true,"depth_near":0,"depth_far":128}
```

Use the same JSON after `//mineagent capture section ` in game. Positive retains `dot(position - plane_point, plane_normal) >= 0`; negative retains the opposite side. `cap` adds contrasting orange cut surfaces. Region bounds only limit reads/work: 32,768 blocks, at most 128 per axis, loaded client chunks only. Meshing is spread over client ticks. No world blocks or player chunk meshes are modified. These are static architectural diagrams: fluids, entities and special block-entity rendering are omitted; translucent geometry is treated as opaque, and alpha-cutout/model overlaps can make caps approximate. Results report limitations and counts. Use ordinary color captures for full scene appearance.

Files are saved under the Minecraft run directory in `mineagent-logs/captures/`, with `captures.jsonl` audit entries. Depth PNGs have `.pfm` and `.json` companions. Color and depth PNGs appear in the UI and MCP image results. Extra rendering still costs CPU/GPU time; pixel readback is fenced and file encoding runs in the background.

## Development

See the [developer documentation](docs/README.md) for implementation status, MCP/Python APIs, geometry, capture architecture and design research.

Fixed stack:

- Minecraft 1.21.10
- Java 21
- Fabric Loader 0.19.2
- Fabric API 0.138.4+1.21.10
- Fabric Loom 1.16-SNAPSHOT
- Mojang mappings

Compile:

```text
./gradlew compileJava
```

Compile both source sets, run regression checks, and build the mod:

```text
./gradlew check build
```

Run the dependency-free regression suite by itself with `./gradlew regressionTest`.
It exercises core algorithms and runtime policy without starting Minecraft or calling providers.

Optional real-GPU validation: `./gradlew captureGpuTest` uses an invisible OpenGL window and does not open a game world. It is separate from CI checks.

Run the development client:

```text
./gradlew runClient
```

Detailed active-development notes are maintained in the workspace-level `docs/` directory.
