# Full access and explicit parallel cameras

Implemented 2026-09-07.

## Commands

- `/mineagent` starts the local MCP host and selects the external host mode.
- `/mineagent web` starts the browser host. `/mineagent host` is an alias; both also support the existing start/stop/status subcommands.
- `/mineagent permission full` disables sandbox selection, overlays and all spatial edit limits. No complete selection is needed. `/mineagent permission strict` restores sandbox enforcement; an existing session selection is retained while full is active.
- `/mineagent capture axo "100,70,100" 135 35.264 48 1024 768` captures a single orthographic image. `parallel` and `orthographic` are aliases. Pixel dimensions are optional for commands and default to 512 by 512.
- Both `/mineagent` and `//mineagent` roots still require operator/cheat permission level 2.

## Camera contract

`mineagent_orthographic_capture` replaces `mineagent_sandbox_isometric_capture`:

```json
{"target":"100,70,100","yaw_degrees":135,"pitch_degrees":35.264,"view_height":48,"width":1024,"height":768}
```

All six fields are required for the tool. `target` uses the existing absolute/named-anchor block coordinate parser; its block center is the image center. Player-relative `~` is rejected. Minecraft yaw 0 looks +Z, 90 looks -X; positive pitch looks down, with -90 through 90 accepted. `view_height` is the vertical span in blocks, from 0.25 to 4096. Horizontal span follows output aspect ratio. Width is 256–1920 pixels; height is 256–1080.

The camera is placed backwards along the chosen viewing direction from the target. Projection is truly orthographic; no sandbox or requested bounding box determines framing. Each invocation renders one color image, plus an aligned depth preview if requested, and the model chooses subsequent angles and targets freely. There is no automatic startup capture or fixed eight-view set. The existing post-edit capture cadence and client synchronization barrier remain in place. Python edit plans require the same explicit camera object as their `capture` parameter; preview and scripts without edits do not.

GPU output still suppresses overlays/target outline, temporarily normalizes lighting, restores client state, saves PNGs and updates the capture index. Color images are rendered screenshots. Optional `include_depth` adds GPU depth PNG/PFM/calibration data; `mineagent_depth_capture` is the parallel shortcut. `mineagent_section_capture` adds a private mesh and cutting plane. See [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md) for current channels and limits.

## Full-mode behavior

Shared region clipping and individual position predicates bypass only the sandbox when full is explicitly selected. Geometry, mesh, Python plans, region transforms and clipboard tools retain world limits, masks and per-operation budgets. Prototype sandboxes are cleared and unavailable in full mode. History remains one record per undo/redo; after switching back to a bounded mode, an agent history record outside the active boundary is rejected intact before any world write, preserving the record for a later retry.

Web permission controls and saved project/global configurations support full without dummy coordinates. An incomplete strict project configuration can be saved so that reloading it cannot reactivate a previous full permission. MCP state reports `sandbox_enabled`, `can_edit`, and null `active_edit_bounds` in full mode. Sandbox raycasting remains tied to a selection; use free raycasting or either explicit GPU camera in full mode.

## Validation and remaining runtime checks

The Gradle build compiles common/client code and runs regression checks for full/bounded mode transitions, configuration reload, camera angles and required arguments, command aliases with absolute/anchor targets, and explicit Python capture scheduling. The shared checks do not validate rendered pixels. The separate `captureGpuTest` passed 12 GPU/bytecode checks, and the updated Fabric development client launched successfully on 2026-09-07. Actual in-world camera framing and section appearance still require manual verification. Client and server must use the same updated mod because the GPU request payload changed.
