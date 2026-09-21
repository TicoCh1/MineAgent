# MineAgent Codex-Style Visible Plan

## Purpose

MineAgent now includes a Codex-style visible plan surface for the built-in OpenAI/Claude host loop. The goal is not to make planning a Minecraft edit primitive. The goal is to let the model maintain a compact, user-visible progress state during long building runs, similar to Codex's `update_plan` behavior.

## Design

The implementation has three layers:

1. `AgentHostToolRegistry`
   - Provides `mineagent_update_plan` as a built-in host tool.
   - This tool is passed to the built-in provider loop before the MCP tool list.
   - It is not exposed by the external MCP endpoint, so `tools/list` for Codex/Claude external hosts remains stable.

2. `AgentPlanStates`
   - Stores one plan snapshot per player.
   - A snapshot contains an optional explanation and a full ordered list of steps.
   - Each step has one of three statuses: `pending`, `in_progress`, or `completed`.

3. Native UI state
   - `AgentUiStatePayload` carries the serialized plan snapshot.
   - `ClientAgentUiState` keeps the current snapshot.
   - `MineAgentControlScreen` renders a right-panel `Progress` section using simple status markers.

## Tool Contract

Tool name:

```text
mineagent_update_plan
```

Scope:

- Built-in host only.
- Not an external MCP primitive.
- Not a world edit.
- Not a counted operation.
- Does not satisfy capture cadence.

Input shape:

```json
{
  "explanation": "Optional short reason for the update.",
  "plan": [
    {
      "step": "Inspect sandbox and pick material palette",
      "status": "completed"
    },
    {
      "step": "Block out castle massing",
      "status": "in_progress"
    },
    {
      "step": "Capture and refine silhouette",
      "status": "pending"
    }
  ]
}
```

Behavior:

- `plan` is the full current plan, not a patch.
- At most 20 steps are accepted.
- Step text is clipped to 180 characters.
- Explanation text is clipped to 512 characters.
- At most one step may be `in_progress`.
- `[]` intentionally clears the visible plan.

## Prompting Rule

The stable system prompt tells the model to use the plan tool only for non-trivial multi-phase build tasks. The intended behavior is:

- Create a short plan when a task has meaningful phases.
- Mark exactly the current phase as `in_progress`.
- Mark completed phases as `completed` after tool evidence supports the transition.
- Update the plan when screenshots, tool failures, clipping, or material choices change the approach.
- Avoid single-step plans for trivial work.

## Why This Follows Codex

Codex's public behavior separates visible planning from domain tools: the plan is host-side state, not a shell command and not an MCP server capability. MineAgent follows the same split:

- Minecraft tools remain about sandbox state, geometry, palette lookup, history, and perception.
- The built-in host adds a separate planning/status tool around those domain tools.
- External MCP hosts can use their own planning surfaces without MineAgent changing its MCP tool inventory.

This keeps external host compatibility and prompt-cache stability cleaner while still giving the built-in MineAgent loop a visible long-task progress panel.
