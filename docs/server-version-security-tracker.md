# MineAgent Server-Version Security Tracker

Updated: 2026-05-17

This tracker records security work that is intentionally deferred until MineAgent moves from the current single-player / local-agent focus toward a real multiplayer server mode. Do not treat these items as required for the current single-player milestone unless the project direction changes.

## Already Addressed In Current Code

- Region-size DoS guard for world write services: geometry and region edit operations clip candidate AABBs to the active sandbox and world height before traversal, then enforce a synchronous traversal budget. This covers oversized `pos1` / `pos2`, size, radius, height, and stack-count inputs that could otherwise force huge server-thread loops even when the sandbox is small.

## Deferred Server-Mode Work

1. Command and remote-control permission model
   - Keep all MineAgent commands operator / cheat-level only today.
   - Current sandbox permission modes (`strict`, `manual_expand`, `auto_expand_air`) are local per-player workflow controls, not a multiplayer authorization model.
   - Before server mode, design explicit per-player approvals for agent start, continuation, external MCP access, capture, and destructive tools.
   - Re-check every `mineagent` and `//mineagent` command path after new commands are added.

2. External MCP transport hardening
   - Add an authentication token or equivalent capability secret for local HTTP MCP access.
   - Bind MCP sessions to the owning player and reject cross-player tool/resource access.
   - Add request body size limits, method/path validation, per-session rate limits, and clearer shutdown semantics when host mode changes.
   - Review CORS and loopback binding before exposing anything beyond local single-player use.

3. Client capture request trust boundary
   - Treat client-returned capture metadata, request ids, and paths as untrusted in multiplayer.
   - Bind pending capture requests to player UUID/session identity.
   - Accept only server-issued request ids and server-approved capture roots.
   - Prevent one client from satisfying or spoofing another player's capture request.

4. Built-in host versus external MCP cadence enforcement
   - Built-in agent batches currently enforce counted-operation and capture cadence as a runtime policy.
   - External MCP hosts still need equivalent policy across independent `tools/call` requests if they become a server-facing surface.

5. API key and provider log exposure
   - API keys are session memory only, but command text and backend/provider logs can still expose sensitive data.
   - For server mode, prefer environment/server-side secret injection, stricter redaction, and per-player visibility rules for logs.

6. Undo/redo sandbox policy
   - Intentionally deferred.
   - Current single-player behavior may replay an old edit record even if the current sandbox later changed.
   - Do not change this for now; revisit only when designing server-mode history ownership, approval, and sandbox migration rules.

7. Virtual camera and free capture policy
   - Intentionally deferred.
   - Current virtual camera behavior is acceptable for the single-player/local-agent phase.
   - Revisit only if server mode needs anti-spectator, privacy, or cross-player visibility rules.

8. Dedicated-server threat model
   - Before claiming dedicated-server support, write a threat model covering malicious clients, compromised external hosts, provider failure modes, runaway tool loops, log retention, and player data exposure.
