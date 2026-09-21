# Third-party Source Notices

## MoreScript

- Author/copyright: Copyright (c) 2026 Tang (TangciSC).
- Source: https://github.com/TangciSC/MoreScript
- License: GPL-3.0-or-later; MineAgent uses these adaptations under GPL version 3, consistent with its GPL-3.0-only distribution.
- Full upstream license: `licenses/MoreScript-LICENSE.txt` in the mod resources and distribution JAR.

Modified for MineAgent on 2026-09-05 and 2026-09-06:

- `geometry/mesh/ShapeMeshes.java` adapts the formulas in MoreScript's `src/client/java/com/morescript/tools/ShapeTool.java`. Axiom/ImGui state is removed; input validation and common transforms are added; the duplicate pole ring in sphere parameterization is corrected.
- `geometry/mesh/MeshMaterials.java` adapts the template arrangements and shape/color selection approach from `tools/shared/VoxelBlockStates.java`, `TextureColorResolver.java` and `OklabColor.java`. It uses Mojang-mapped Minecraft states, actual outline-shape sampling and MineAgent's bundled palette instead of Axiom/client texture extraction.
- `palette/Oklab.java` extracts the shared MoreScript-derived perceptual color conversion used by both catalog queries and mesh coloring.
- `geometry/mesh/MeshFitter.java` adapts the overlap/excess-volume scoring in `rust/voxel_lib/src/lib.rs`. The implementation is a bounded Java backend with deterministic choices and explicit sampling resolution, rather than a Rust/JNI runtime.
- `SurfaceMeshes`, `MeshVolume` and `ModelAssetReader` use the corresponding modelling, voxelization and OBJ/UV behavior as references, with independent Java implementations for hull construction, BVH queries and confined model assets.

- `data/mineagent/python/api.py` rewrites scripting behavior from `src/client/java/com/morescript/exec/ScriptBuiltins.java` and the `api/block`, `api/edit`, `api/math`, and `api/color` packages. It replaces raw numeric states, unbounded reads, direct world writes and Lua tables/imports with namespaced states, explicit snapshots, registered edit plans and Python containers/modules.
- `data/mineagent/python/noise.py` ports formulas from `rust/noise_lib/src/hash.rs` and `rust/noise_lib/src/noise/` (including simplex gradients and branch calculations). Python double arithmetic replaces Rust f32/fused arithmetic. Work limits and explicit argument checks are added. MoreScript's aggregate Metaball/Splatter wrappers reference closed-source Axiom implementations; MineAgent's two substitutes are independent compact-support fields and are explicitly reported as numerically different.
- `agent/python/PythonProcess`, `PythonSnapshot`, `PythonTools` and `data/mineagent/python/worker.py` implement MineAgent's process, snapshot, restricted Python surface and tool orchestration. No Lua runtime is embedded.

These adaptations are provided without warranty, including implied warranties of merchantability or fitness for a particular purpose, as provided by the GPL. MoreScript's original copyright and license remain applicable to adapted material. No Axiom binaries, MoreScript native binaries, or Minecraft texture assets are bundled by this change.
