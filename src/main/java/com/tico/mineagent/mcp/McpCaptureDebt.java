package com.tico.mineagent.mcp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tico.mineagent.agent.AgentToolMetadata;
import com.tico.mineagent.agent.python.PythonTools;

/** Reconcile capture debt from returned execution evidence, never from a prepared Python plan. */
public final class McpCaptureDebt {
    private McpCaptureDebt() { }

    public static int afterPython(int previous, JsonObject arguments, boolean ok, JsonObject content) {
        if (previous < 0) throw new IllegalArgumentException("Capture debt must be nonnegative.");
        // A failed plan may have applied partial edits. Its planned captures are not acknowledgements.
        if (!ok) return Math.max(previous, 4);
        if (flag(arguments, "preview") || flag(content, "preview")) return previous;
        if (content == null || !content.has("results"))
            return hasPlannedOperations(content) ? Math.max(previous, 4) : previous;
        if (!content.get("results").isJsonArray()) return Math.max(previous, 4);

        int debt = previous;
        for (JsonElement element : content.getAsJsonArray("results")) {
            if (!element.isJsonObject()) return Math.max(debt, 4);
            JsonObject result = element.getAsJsonObject();
            if (!result.has("tool") || !result.get("tool").isJsonPrimitive()
                    || !result.getAsJsonPrimitive("tool").isString()
                    || !result.has("ok") || !result.get("ok").isJsonPrimitive()
                    || !result.getAsJsonPrimitive("ok").isBoolean()) return Math.max(debt, 4);
            String name = result.get("tool").getAsString();
            if (!result.get("ok").getAsBoolean()) return Math.max(debt, 4);
            AgentToolMetadata metadata = AgentToolMetadata.forName(name);
            if (metadata.captureTool()) debt = 0;
            else if (metadata.countedOperation()) {
                if (PythonTools.EXECUTE.equals(name)) return Math.max(debt, 4);
                if (debt < 4) debt++;
            }
        }
        // A contradictory successful result with a nonempty plan and no execution evidence
        // must still require an observation rather than silently assuming the plan was captured.
        if (content.getAsJsonArray("results").isEmpty() && hasPlannedOperations(content)) return Math.max(debt, 4);
        return debt;
    }

    private static boolean flag(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                && object.getAsJsonPrimitive(key).isBoolean() && object.get(key).getAsBoolean();
    }

    private static boolean hasPlannedOperations(JsonObject content) {
        if (content == null) return false;
        if (content.has("planned_operations") && content.get("planned_operations").isJsonPrimitive()
                && content.getAsJsonPrimitive("planned_operations").isNumber()
                && content.get("planned_operations").getAsDouble() > 0) return true;
        return content.has("operations") && content.get("operations").isJsonArray()
                && !content.getAsJsonArray("operations").isEmpty();
    }
}
