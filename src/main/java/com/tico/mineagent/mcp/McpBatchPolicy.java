package com.tico.mineagent.mcp;

import java.util.List;
import com.tico.mineagent.agent.AgentToolMetadata;
import com.tico.mineagent.agent.python.PythonTools;

/** Legacy JSON-RPC arrays are a bounded extension; single calls also keep cross-call capture debt. */
public final class McpBatchPolicy {
    private McpBatchPolicy() { }
    public static String validate(List<String> names, int outstandingOperations) {
        if (names.contains(PythonTools.EXECUTE)) return names.size() == 1 && outstandingOperations == 0 ? null
                : "Python execution must run alone after the preceding operations have been captured.";
        int operations = 0, queries = 0, pending = outstandingOperations;
        for (String name : names) {
            AgentToolMetadata metadata = AgentToolMetadata.forName(name);
            if (metadata.queryTool()) queries++;
            if (metadata.captureTool()) pending = 0;
            if (metadata.countedOperation()) { operations++; pending++; }
            if (pending > 4) return "A capture is required after every group of 1-4 counted operations.";
        }
        if (operations > 16 || queries > 16) return "An MCP batch allows at most 16 counted operations and 16 non-capture queries.";
        if (operations > 0 && pending > 0) return "A counted-operation batch must end with a capture after its last operation group.";
        return null;
    }
}
