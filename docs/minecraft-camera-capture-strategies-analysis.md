# Minecraft Camera Capture Strategies for MineAgent

本文从 MineAgent 的 agent 视觉感知需求出发，比较 Minecraft 社区中与“脱离玩家视角、额外相机、离屏截图、服务器渲染、远程监控”有关的方案。原始 Tweakeroo free camera 分析已合并到本文，并扩展到 MultiCam、Stage Cam、Camera Obscura、Camera/CCTV 类 mod、Isometric Renders、Diligent Stalker、Immersive Portals，以及 Voxy/Distant Horizons/Sodium/Iris/Nvidium 等兼容变量。

目标不是做玩家可控摄影机，而是回答：MineAgent 能否从指定位置和方向得到一张图，最好不影响玩家当前屏幕，并尽可能知道这张图和真实世界方块之间的关系。

## Implementation update (2026-09-07)

The current implementation uses explicit perspective/parallel cameras, optional GPU depth, and private-mesh architectural sections. No automatic startup capture, sandbox-based camera framing or fixed eight-view set remains. The strategy comparisons below are architectural research; use [gpu-depth-section-implementation.md](gpu-depth-section-implementation.md) and [current-implementation-status.md](current-implementation-status.md) for shipped behavior and validation limits.

## Executive Summary

推荐路线：

1. **MVP：服务器端结构化感知 + 可选 Camera Obscura 式 raycast 图像**
   - 最稳定，不影响玩家屏幕，不依赖玩家显卡/光影/渲染优化 mod。
   - 图像不等于玩家真实画面，但像素到世界射线/方块映射最可控。
2. **第二阶段：客户端离屏 framebuffer / 第二窗口渲染**
   - 参考 MultiCam 和 Stage Cam。
   - 能接近玩家真实视觉，包括资源包、光影、实体、粒子，但性能和兼容成本高。
3. **避免作为 MineAgent 主方案：Tweakeroo 式临时切主相机**
   - 工程量最小，但会影响玩家屏幕，至少有一帧闪烁风险。
   - 可作为开发调试工具，不适合作为 agent 常规感知链路。

关键判断：

- 如果使用客户端主渲染管线，截图通常会绑定玩家当前图形栈：资源包、Sodium/Iris、shader、Voxy/Distant Horizons、Nvidium 等都可能进入结果。
- 如果使用服务器 raycast renderer，截图通常不绑定玩家 shader，也不绑定客户端优化/渲染引擎，但视觉真实性较低。
- Voxy/Distant Horizons 这类突破视距上限的 LoD mod 提供的是近似远景，不是完整方块数据。对 agent 建筑编辑，不能把 LoD 画面当作可编辑方块真相。

## Source Links

## Local License Notes For Implemented GPU Capture

- `git-reference/MultiCam` is MPL-2.0. MineAgent used it as an architectural reference for offscreen render target redirection, camera invokers, and extra render passes, but did not copy MPL source files into the GPL codebase.
- `git-reference/stage-cam` is MIT. Its second-window / second-pass approach is compatible with direct reference, but MineAgent currently implements a no-second-window offscreen `TextureTarget` capture path instead.
- `git-reference/isometric-renders` is MIT. MineAgent studied the high-level area-overview idea. Current ordinary parallel captures use an explicitly configured camera with the normal client renderer; sections use independent Fabric model tessellation and clipping, without importing Isometric Renders' mesh/export stack.
- The implemented MineAgent GPU captures are ordinary rendered screenshots only. They are not raycast multi-channel outputs.

Local reference:

- Tweakeroo camera entity: `git-reference/tweakeroo/src/main/java/tweakeroo/util/CameraEntity.java`
- Tweakeroo camera helpers: `git-reference/tweakeroo/src/main/java/tweakeroo/util/CameraUtils.java`
- Tweakeroo player/camera mixins:
  - `git-reference/tweakeroo/src/main/java/tweakeroo/mixin/MixinEntity.java`
  - `git-reference/tweakeroo/src/main/java/tweakeroo/mixin/MixinEntityPlayerSP.java`
  - `git-reference/tweakeroo/src/main/java/tweakeroo/mixin/MixinEntityRenderer.java`
  - `git-reference/tweakeroo/src/main/java/tweakeroo/mixin/MixinRenderGlobal.java`
  - `git-reference/tweakeroo/src/main/java/tweakeroo/mixin/MixinPlayerControllerMP.java`

Community projects checked:

- MultiCam: https://modrinth.com/mod/multicam
- MultiCam source: https://github.com/BasiqueEvangelist/MultiCam
- Stage Cam: https://www.curseforge.com/minecraft/mc-mods/stage-cam
- Camera Obscura: https://modrinth.com/mod/camera-obscura
- CamHeads: https://modrinth.com/mod/camera-head
- CameraCraft: https://modrinth.com/mod/cameracraft
- CCTVCraft: https://modrinth.com/mod/cctvcraft
- Isometric Renders: https://modrinth.com/mod/isometric-renders
- Isometric Renders docs: https://docs.wispforest.io/isometric-renders/home
- Diligent Stalker: https://staging.modrinth.com/mod/diligentstalker
- Immersive Portals: https://modrinth.com/mod/immersiveportals
- Immersive Portals implementation details: https://qouteall.fun/immptl/wiki/Implementation-Details.html
- Immersive Portals config notes: https://qouteall.fun/immptl/wiki/Config-Options.html
- Voxy: https://modrinth.com/mod/voxy
- VoxyServer: https://modrinth.com/mod/voxyserver
- Distant Horizons: https://modrinth.com/mod/distanthorizons
- Iris Distant Horizons docs: https://shaders.properties/current/reference/mod-support/distant_horizons/
- Sodium: https://modrinth.com/mod/sodium
- Iris: https://modrinth.com/mod/iris
- Nvidium: https://legacy.modrinth.com/mod/nvidium

## Strategy Matrix

| Strategy | Screen impact | Visual fidelity | Pixel-to-block mapping | Performance cost | Singleplayer | Multiplayer/server | Graphics customization |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Tweakeroo-style main camera swap | High risk, visible flicker | High, uses current client render | Medium | Low to medium per capture | Easy | Client-side only; may be seen as cheating | Bound to current client graphics stack |
| Client offscreen framebuffer / second window | None if done correctly | High | Medium | High; extra render pass | Good | Needs permission policy; client can lie | Bound to current client graphics stack unless isolated |
| Server raycast renderer | None | Medium to low | High | CPU heavy, resolution/range dependent | Good | Strong, server authoritative | Not bound to player shader; custom renderer controls style |
| CCTV/camera feed blocks | Usually none for main view | Medium to high if client-rendered | Low to medium | Persistent extra render/feed cost | Good | Requires both sides or client-side limits | Depends on implementation |
| Isometric/object/area renderer | None or separate UI | Medium, not first-person | High for selected area | High for huge exports | Good | Usually client-side tool; server data limits apply | Customizable output, not player POV |
| Remote entity/spectator camera | Affects player view | High | Medium | Similar to normal rendering + chunk loading | Good | Needs server cooperation; cheat-sensitive | Bound to client graphics stack |
| Portal renderer architecture | None as a library pattern | High | Medium | Very high with recursion | Complex | Requires both sides | Very sensitive to shaders/render mods |

## Strategy 1: Tweakeroo-Style Main Camera Swap

### Implementation

Tweakeroo’s Free Camera creates a client-only `CameraEntity` that extends the local player class, copies the real player position, sets `noClip`, returns spectator from `isSpectator()`, then calls `mc.setRenderViewEntity(camera)`.

Relevant local code:

- `CameraEntity.java:173`: create camera from real player.
- `CameraEntity.java:178`: set `noClip = true`.
- `CameraEntity.java:217`: create and set camera.
- `CameraEntity.java:223`: call `setRenderViewEntity(camera)`.
- `CameraEntity.java:230`: restore original render view entity.

It also intercepts:

- Mouse rotation: `MixinEntity.java:76`.
- Real player movement input: `MixinEntityPlayerSP.java:97` and `DummyMovementInput.java`.
- Attack/use inputs: `MixinPlayerControllerMP.java`.
- Hand rendering: `MixinEntityRenderer.java:179`.
- Real player visibility: `MixinRenderPlayer.java:19`.
- Terrain/chunk rebuild: `MixinRenderGlobal.java` and `CameraUtils.markChunksForRebuild`.

### Performance

Low overhead if used for one capture, because it reuses the existing main render pass. No second full render is required if we simply wait for the next frame and capture the main framebuffer.

However:

- It may stall or flicker for one frame.
- If camera jumps into unloaded/edge chunks, terrain may not be ready.
- Rebuilding chunks around the camera can create a visible hitch.

### Singleplayer and Server Feasibility

Singleplayer:

- Easy technically.
- No server permission issues if used locally.

Multiplayer:

- It is a client-side freecam-like feature. Many servers consider this cheating.
- It should be locked behind MineAgent permission rules and ideally disabled unless player has OP/cheats.

### Graphics Customization

Because it uses the normal client render, the screenshot is effectively the player’s current visual stack:

- Resource packs: yes.
- Shader packs: yes, if active.
- Sodium/Nvidium/Voxy/Distant Horizons: likely yes, depending on their current render participation.
- Custom MineAgent “neutral render style”: hard, unless we temporarily disable shader/HUD/effects or use a separate render path.

### Compatibility

- **Voxy/Distant Horizons:** If their far terrain renderer participates in the main render pass, screenshots may include LoD terrain. This can be visually useful but not exact block truth.
- **Sodium/Nvidium:** May work because we reuse the main pipeline, but mixins against renderer internals become fragile.
- **Iris shaders:** Output will include shader effects. Temporal effects such as TAA, motion blur, bloom, exposure adaptation may look unstable after a sudden camera jump.
- **Other camera mods:** High conflict risk because several mods redirect the same camera/player rotation methods.

### MineAgent Fit

Good as a quick debug command:

`capture_at(pos, yaw, pitch, mode=main_camera_swap)`

Not recommended as the final agent perception backend because it affects the player screen.

## Strategy 2: Client Offscreen Framebuffer or Second Window

Representative projects:

- MultiCam
- Stage Cam
- Immersive Portals compatibility framebuffer mode as a rendering-pattern reference

### Implementation

This family renders an additional viewpoint without replacing the player’s main view. Community evidence:

- MultiCam states it renders multiple camera viewpoints without running another Minecraft client and opens a camera POV window.
- MultiCam requires Sodium and notes that rendering is single-threaded and causes FPS penalty.
- Stage Cam opens a second window while keeping the main window in first person; it renders clean camera feed without HUD/hotbar/chat/inventory.
- Stage Cam explicitly says the scene is rendered twice per frame.

Likely implementation shape for MineAgent:

1. Store target camera state: position, yaw, pitch, FOV, dimension.
2. Create or reuse a `RenderTarget`/framebuffer at requested screenshot size.
3. Temporarily set up a secondary `Camera` and projection matrix.
4. Render world into the offscreen target.
5. Read pixels from the offscreen target.
6. Restore GL/RenderSystem state, main framebuffer, projection, viewport, scissor, shader state.
7. Return PNG plus camera matrices.

This is conceptually similar to portal rendering’s second algorithm: render a different view to another framebuffer, then optionally draw it elsewhere. Immersive Portals documents both stencil-buffer portal rendering and framebuffer-first compatibility rendering.

### Performance

Cost is approximately one extra world render per capture or per camera feed.

Factors:

- Resolution: 512x512 is much cheaper than 1920x1080.
- Entities/block entities/particles: expensive; MultiCam added controls to disable them.
- Shader packs: can multiply cost, especially shadows, TAA, volumetrics, reflections.
- Readback: GPU-to-CPU pixel read can stall the render thread.
- Multiple captures: must rate-limit aggressively.

For MineAgent, this should be request-based, not continuous 60 FPS. A single 512x512 or 768x768 capture every few seconds is realistic; multiple high-res captures per agent turn is risky.

### Singleplayer and Server Feasibility

Singleplayer:

- Feasible if implemented in the client source set.
- No server networking needed for image capture if the client already has chunks loaded.

Multiplayer:

- Client can render only what it has loaded locally.
- Server-side permission is still needed because offscreen camera can reveal information from angles the player is not currently viewing.
- MultiCam’s own policy requires host, permission level 2, or a server permission node.

### Graphics Customization

By default, the offscreen render is bound to the active client render engine and graphics state:

- Current resource packs: yes.
- Current shader pack: likely yes.
- Current Sodium/Iris pipeline: yes if world rendering is delegated through them.
- FOV can be custom if the render pass controls projection.
- HUD/hand/block outline can be hidden.
- Entities, block entities, particles can be toggled if hooks are placed around their render stages.

Can we force a non-shader neutral render while player uses shaders?

- Possible in principle, but not cheap. Iris shader state is global-ish from the perspective of vanilla rendering. Temporarily disabling shaders for offscreen render risks state bugs and visual artifacts.
- Safer: expose two capture modes:
  - `visual/current_client`: uses exactly player graphics stack.
  - `neutral/server_or_raycast`: bypasses client shaders.

### Compatibility

- **Sodium:** MultiCam explicitly requires Sodium; that means a second-view renderer can target Sodium rather than fight it. MineAgent must either support vanilla+Sodium separately or choose one supported path.
- **Iris shaders:** Stage Cam warns about Bloom and TAA artifacts. Temporal shader effects are especially risky because offscreen camera jumps break assumptions about continuous frame history.
- **Nvidium:** Nvidium replaces Sodium backend using NVIDIA mesh shaders and disables itself when Iris shaders are active. Any custom offscreen world render must be tested with it; assumptions about terrain buffers may fail.
- **Voxy/Distant Horizons:** LoD renderers may use their own passes and projection assumptions. They may or may not render correctly into an offscreen target unless explicitly supported. Voxy’s own page says shaders must explicitly support Voxy; recent changelog mentions projection matrix compatibility improvements, which implies projection changes are a known compatibility edge.
- **ReplayMod/camera mods:** Modpacks around Distant Horizons note many camera mods that deeply touch the render pipeline can break. Offscreen camera is exactly that class of feature.

### MineAgent Fit

Best long-term “what the player would visually see” solution, but high engineering risk. Use after server-side perception tools exist.

## Strategy 3: Server-Side Raycast Renderer

Representative project:

- Camera Obscura

### Implementation

Camera Obscura is server-side/singleplayer and does not require client-side mods when used on a server. Its page says everything is rendered on the server using raycasting. It can save PNG files or create map items. Configs include render distance, entity rendering, fullbright, FOV, biome blend, permission level, and scale.

The general algorithm:

1. Define camera transform and FOV.
2. For each output pixel, cast a ray into the server world.
3. Find the first intersected block/entity.
4. Sample block model/texture/color/light.
5. Write pixel.

Camera Obscura also documents limitations:

- Entity rendering is slow and incomplete.
- Liquids are blocky.
- Lighting is hard.
- Portals use placeholder black.
- Models larger than one block can be cut off.
- Very large coordinates can break.

### Performance

CPU-bound and scales with:

- Width x height.
- Ray max distance.
- Model/texture complexity.
- Entity rendering.
- Biome blending/light sampling.

It avoids GPU readback and client render thread contention, but can consume server CPU. For agent perception, 256x256 to 768x768 is plausible. 1280x1280 or multi-angle batches need queueing and tick-budgeting.

### Singleplayer and Server Feasibility

Singleplayer:

- Excellent. The integrated server has authoritative blocks.

Dedicated server:

- Excellent from permission/data standpoint.
- Requires mod installed server-side.
- No client graphics dependency.
- Can access loaded chunks. To render unloaded chunks, it must either load them or use region-file access/cache carefully.

### Graphics Customization

This is the strongest option for custom visual styles:

- Not bound to player shader.
- Not bound to Sodium/Iris/Nvidium.
- Can provide deterministic palettes, fullbright, block-id overlays, depth maps, normal maps, segmentation maps, or material masks.
- Can output both RGB image and per-pixel metadata, which is very valuable for agent reasoning.

Weakness:

- It will not match player’s shader/resource-pack visuals unless we implement resource-pack/model support carefully.
- If the agent needs “what the builder sees with shaders,” this is the wrong backend.

### Compatibility

- **Voxy/Distant Horizons:** Irrelevant unless we intentionally read their LoD databases. Server raycast sees actual server world, not client LoD approximations.
- **Sodium/Iris/Nvidium:** Irrelevant.
- **Rendering engine mods:** Irrelevant.
- **Resource packs:** Need deliberate support. Server may not know client-only packs. For deterministic MineAgent perception, that is a feature, not a bug.

### MineAgent Fit

Best baseline for agent perception. It can return:

- RGB approximation.
- Depth buffer.
- Hit block position per pixel or per sampled grid.
- Block state/material ID.
- Confidence/loaded-chunk mask.

For model 3D spatial grounding, this is more useful than a pretty shader screenshot.

## Strategy 4: Camera/CCTV Feed Mods

Representative projects:

- CamHeads
- CameraCraft
- CCTVCraft

### Implementation

These mods add in-world camera/monitor gameplay:

- CamHeads connects named player heads as camera/monitor. Its page says camera radius is 100 blocks from the monitor and cameras do not work outside preload.
- CameraCraft adds portable camera, video cameras, and a computer to view camera feeds.
- CCTVCraft adds remotely viewable cameras and monitors/apps as part of a security system.

Implementation is usually one of:

- Client render-to-texture from camera blocks.
- Server-assisted camera state with client display.
- Simplified sampled view in a GUI/monitor texture.

### Performance

Persistent camera feeds are expensive if rendered continuously.

Cost controls seen in the ecosystem:

- Limited radius/preload.
- Low monitor resolution.
- Only render when GUI/monitor is visible.
- Restrict entity/particle rendering.

### Singleplayer and Server Feasibility

Singleplayer:

- Feasible and user-friendly.

Multiplayer:

- Usually requires both client and server for block/item/camera state.
- Security/anti-cheat concerns are part of the gameplay design.

### Graphics Customization

If client-rendered:

- Likely bound to active client graphics stack.

If simplified/texture-based:

- More customizable but less faithful.

CamHeads says textures can be changed and camera operation depends on names, not texture, but its camera visibility is bounded by preload. For MineAgent, this reinforces the chunk-loaded limitation.

### Compatibility

- Same risks as offscreen render if it uses real world rendering.
- Lower risk if it uses simplified sampling.
- Monitor GUIs may conflict less than render pipeline rewrites, but camera feeds still need terrain/entity render hooks.

### MineAgent Fit

Useful UX inspiration, not core perception backend. A future “agent camera marker” item could borrow concepts, but the tool API should stay independent from placed monitor gameplay.

## Strategy 5: Isometric/Object/Area Renderer

Representative project:

- Isometric Renders

### Implementation

Isometric Renders creates high-resolution renders of game objects: items, blocks, entities, and world areas. It supports transparent backgrounds, GUI-adjustable scale/position, area selection, batch export, and high export resolutions.

Its docs warn that large images are CPU/GPU intensive and that exports around 6000x6000 can noticeably slow the system. It caps resolution at 16384x16384 unless unsafe mode is enabled.

### Performance

Good for one-off area/object renders; expensive for very high resolution or batch export.

Unlike first-person screenshot, it can constrain the scene to a selected area, which reduces ambiguity and can be ideal for documentation-like views.

### Singleplayer and Server Feasibility

Primarily client-side. It renders known client data. For server use, it would need either client cooperation or a server-side renderer variant.

### Graphics Customization

High output customization:

- Transparent background.
- Scale/position.
- Batch export.
- Area-specific render.

It is not meant to reflect the player’s exact first-person shader view. For MineAgent, that is fine if the goal is structured spatial overview.

### Compatibility

- If it uses vanilla/client rendering internals, it can be affected by renderer mods.
- Because it is not live first-person world rendering, shader/temporal effects are less central, but large offscreen targets still stress the graphics stack.

### MineAgent Fit

Excellent for “show me this sandbox from an orthographic/isometric angle.” Less useful for “what does the player see from here?”

## Strategy 6: Remote Entity/Spectator Camera with Chunk Loading

Representative project:

- Diligent Stalker

### Implementation

Diligent Stalker transfers perspective to target entities such as drones/arrows/projectiles. Its project page states that stalkers bypass chunk limits by loading and rendering surrounding chunks regardless of user distance.

This is conceptually closer to remote spectator than offscreen screenshot:

- There is a target entity.
- Player perspective is transferred to it.
- Server or mod cooperates to load chunks around it.

### Performance

Potentially high:

- Additional chunk loading and rendering.
- Entity update/network cost.
- Far-distance exploration can increase server load.

### Singleplayer and Server Feasibility

Singleplayer:

- Feasible.

Dedicated server:

- Requires both-side or server-side mod cooperation.
- Must be permission-gated because it can reveal remote areas.

### Graphics Customization

Bound to client rendering if the view is rendered client-side. If the mod loads chunks for the remote entity, the client can render full detail around that entity, subject to client graphics stack.

### Compatibility

- Similar to regular client world rendering, plus chunk loading interactions.
- Could coexist with Voxy/Distant Horizons, but remote full chunks and LoD systems may disagree on what data is available.

### MineAgent Fit

Useful reference for “how to get remote chunks loaded,” but not a clean screenshot backend. For agent perception, we should not move the player POV unless explicitly requested.

## Strategy 7: Portal Renderer Architecture

Representative project:

- Immersive Portals

### Implementation

Immersive Portals is not a screenshot mod, but its implementation docs are directly relevant. It explains two rasterization approaches:

1. Use stencil buffer and render portals outer-to-inner.
2. Render portal content to another framebuffer first, then draw that framebuffer to the main framebuffer.

It mainly uses the stencil method, with a framebuffer compatibility mode that cannot do accurate portal-in-portal rendering. This is a strong signal: alternate-view rendering is possible, but visibility, recursion, and graphics compatibility are hard.

### Performance

Very high in complex cases. Its config docs mention portal-in-portal layers, portal render limits, lag protection, and extra chunk/entity loading through portals.

### Singleplayer and Server Feasibility

Requires both client and server for full portal gameplay. For MineAgent, we only care about the client renderer architecture pattern.

### Graphics Customization

Bound to client renderer and shader compatibility. Immersive Portals has known sensitivity to Sodium/Iris/OptiFine-style changes. It documents a compatibility render mode for issues with shaders.

### Compatibility

High conflict risk with render mods. The project warns that it deeply changes game internals and is incompatible with many mods; some pages note Sodium/Iris version sensitivity and shader issues.

### MineAgent Fit

Useful as an advanced reference, not something to directly embed. It validates that framebuffer alternate views are viable but costly.

## Graphics Stack Analysis

### If Player Uses Shaders

Client main-camera swap:

- Captures shader output by default.
- Sudden camera jumps can break temporal effects.
- Bloom/TAA/motion blur/exposure can contaminate image.

Client offscreen framebuffer:

- Usually captures shader output if the world render path uses Iris.
- Hard to force a shader-free image without disturbing global renderer state.
- Stage Cam warns specifically about Bloom/TAA artifacts.

Server raycast:

- Not affected by player shader.
- Can offer deterministic fullbright/flat/material views.

Recommendation:

- Do not promise “shader-accurate but stable” in early MineAgent.
- Offer explicit modes:
  - `visual_current_client`: use player graphics, best for aesthetics.
  - `semantic_neutral`: deterministic server/raycast render, best for agent reasoning.

### If Player Uses Voxy or Distant Horizons

Voxy:

- Renders extreme-distance terrain using LoDs.
- Requires OpenGL 4.6 and Sodium.
- Shader packs need explicit Voxy support.
- Recent changelog mentions projection-matrix compatibility improvements, suggesting offscreen/alternate projection renderers are a risk zone.

Distant Horizons:

- Adds simplified terrain beyond vanilla render distance.
- Shader support exists only with compatible shader/Iris/DH versions and shader-specific support.
- LoD generation can be slow and memory-heavy; high distances can stutter.

MineAgent implication:

- Client visual screenshots may include LoD far terrain.
- LoD terrain is not reliable for block-level editing.
- Pixel-to-block mapping should mark LoD regions as approximate or unknown.
- Server/raycast backend should ignore client LoD and use actual loaded/generated chunks.

### If Player Uses Sodium

Sodium rewrites/optimizes client rendering. It is widely used and should be treated as a first-class compatibility target.

- MultiCam requires Sodium.
- Offscreen render may be easier if built with Sodium in mind, but harder if trying to support both vanilla and Sodium through the same hooks.
- Sodium internals change; avoid fragile mixins unless necessary.

MineAgent implication:

- For client offscreen backend, choose a narrow supported set first: vanilla + Fabric API, then Sodium path.
- Build capability detection and fallback to server/raycast capture.

### If Player Uses Nvidium

Nvidium replaces Sodium’s terrain backend with a GPU-driven NVIDIA mesh shader pipeline and disables itself when Iris shaders are active.

Risks:

- Offscreen render may not behave like vanilla chunk rendering.
- Custom framebuffer/projection paths may miss terrain or crash if unsupported.
- GPU-specific bugs are harder to reproduce.

MineAgent implication:

- Treat Nvidium as “best effort.”
- If screenshot fails or returns blank/partial image, fallback to neutral server/raycast mode.

### If Player Uses Iris

Iris loads shader packs and modifies render passes.

Risks:

- Offscreen framebuffer must manage shader state correctly.
- Temporal effects need history per camera; otherwise artifacts appear.
- Shadow maps may be expensive or wrong for multiple cameras.

MineAgent implication:

- Provide a “disable shader for MineAgent capture” option only after careful testing.
- In early versions, either accept shader-bound output or use server/raycast mode.

### If Player Uses Other Camera/Render Mods

High risk classes:

- Mods changing camera entity or third-person camera.
- Mods changing projection matrix.
- Mods adding render-to-texture windows.
- Replay/cinematic mods.
- Portal/mirror mods.

MineAgent implication:

- Client capture backend should expose diagnostics:
  - active camera entity
  - active shader/modded renderer
  - render target size
  - whether output was blank
  - whether LoD was present
- A stable server/raycast fallback is essential.

## Singleplayer vs Dedicated Server

### Singleplayer

Best options:

- Server/raycast renderer: integrated server has authoritative world.
- Client offscreen render: easy to access player graphics and framebuffer.
- Main-camera swap: acceptable for debugging.

Main constraints:

- Integrated server/client threading.
- Avoid freezing render thread with large exports.
- Avoid modifying player view unexpectedly.

### Dedicated Server

Best options:

- Server/raycast renderer installed server-side.
- Client offscreen render only if client mod is installed and server grants permission.

Main constraints:

- Server cannot know client shaders.
- Client screenshots are not authoritative; client can lie if adversarial.
- Remote camera/chunk loading needs permission and load budget.

For MineAgent, server authority matters because agent edits are safety-sensitive. The server should decide sandbox and permitted observation bounds, even if the client produces the image.

## Performance Cost Model

Approximate cost ranking from lowest to highest for one low-resolution capture:

1. Structured block scan / ray samples without image.
2. Server raycast low resolution.
3. Main-camera swap screenshot.
4. Client offscreen framebuffer, no shaders, low resolution.
5. Client offscreen framebuffer with shaders/entities/particles.
6. Multiple live camera feeds or second windows.
7. Portal-style recursive rendering / high-res batch renders / huge LoD views.

For MineAgent:

- Do not render continuously.
- Prefer request/response capture.
- Use small default size, e.g. 512x512.
- Provide optional depth/ID maps at lower or same resolution.
- Queue captures and enforce per-player cooldown.
- Time out and return partial diagnostics rather than stall the render thread.

## Pixel-to-World Mapping

Client raster screenshot:

- Needs camera transform, projection matrix, viewport size, FOV, near/far plane.
- Pixel-to-ray is possible.
- Pixel-to-hit-block still requires depth buffer or raycast reconciliation.
- Shader effects can make pixel color unrelated to first hit block.

Server raycast:

- Pixel-to-hit-block is native.
- Can return exact block position/state/material per pixel.
- Color is approximate unless renderer is very complete.

Recommended MineAgent image payload:

- `image`
- `camera_position`
- `yaw`, `pitch`, `roll`
- `fov`, `aspect`, `projection`
- `dimension`
- `sandbox_bounds`
- `render_backend`
- `loaded_coverage`
- optional `depth_map`
- optional `block_id_map`
- optional `hit_pos_map`
- optional `lod_or_approximation_mask`

## Implementation Recommendation for MineAgent

Phase 1: Non-visual perception foundation

- `get_block`
- `scan_region`
- `find_blocks`
- `sample_rays`
- `height/depth slices`
- palette/material summaries

Phase 2: Server raycast screenshot

- Deterministic neutral output.
- No player screen impact.
- Exact per-pixel hit metadata.
- Configurable render distance and fullbright.

Phase 3: Client visual screenshot backend

- Offscreen framebuffer.
- Hide HUD/hand/block outline.
- Optional entity/block-entity/particle toggles.
- Detect active Sodium/Iris/Voxy/DH/Nvidium.
- Fallback to server raycast when unsupported.

Phase 4: High-fidelity visual backend

- Shader-aware capture.
- Optional per-camera temporal history.
- Optional LoD awareness.
- Robust compatibility matrix.

## Detailed Tweakeroo Notes

Tweakeroo’s free camera remains valuable as a minimal detached-camera reference:

- It proves that client-only camera entity can decouple render view from real player.
- It shows the exact places that break when camera and player diverge: movement input, mouse rotation, attack/use, hand rendering, self-rendering, terrain setup, chunk rebuild.
- It demonstrates lifecycle hygiene: save original render view entity, restore it on disable, and disable on world change.

But it is not sufficient for MineAgent’s final screenshot backend because it uses the player’s main render view and therefore affects the player’s current screen.

## Risk Register

- Main-camera capture causes visible flicker.
- Offscreen client capture can fail silently with renderer mods.
- Shader temporal effects can corrupt one-shot alternate camera output.
- Voxy/Distant Horizons LoD is not block-accurate.
- Client screenshots are not authoritative on multiplayer servers.
- Server raycast images may not match player visuals.
- Large captures can stall render thread or server CPU.
- Unloaded chunks cause missing/blank/approximate views.
- Multiple camera mods can fight over camera entity/projection hooks.
- If API exposes remote viewpoints without sandbox/permission, it becomes a cheat feature.

## Final Recommendation

MineAgent should not choose a single “camera” implementation. It should expose a perception backend abstraction:

- `semantic_scan`: structured block/world data.
- `semantic_raycast_image`: server/raycast, deterministic, screen-safe.
- `client_visual_image`: offscreen client render, high fidelity, best effort.
- `debug_main_camera_image`: temporary camera swap, development only.

Default for agent planning should be `semantic_scan + semantic_raycast_image`. Use `client_visual_image` only when the user explicitly wants aesthetics or shader-accurate screenshots, and always include metadata describing the active render backend and compatibility status.
