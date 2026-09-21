package com.tico.mineagent.mcp;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import net.minecraft.commands.CommandBuildContext;

import com.tico.mineagent.agent.AgentTool;
import com.tico.mineagent.agent.MineAgentToolRegistry;

public final class MineAgentMcpRegistry {
	private final List<AgentTool> tools;
	private final Map<String, AgentTool> toolsByName;
	private final List<MineAgentMcpResource> resources;

	private MineAgentMcpRegistry(List<AgentTool> tools, List<MineAgentMcpResource> resources) {
		this.tools = List.copyOf(tools);
		this.toolsByName = tools.stream().collect(Collectors.toUnmodifiableMap(AgentTool::name, Function.identity()));
		this.resources = List.copyOf(resources);
	}

	public static MineAgentMcpRegistry create(CommandBuildContext registryAccess) {
		MineAgentToolRegistry toolRegistry = MineAgentToolRegistry.create(registryAccess);
		return new MineAgentMcpRegistry(toolRegistry.tools(), MineAgentMcpResources.create());
	}

	public Map<String, AgentTool> toolsByName() {
		return toolsByName;
	}

	public List<AgentTool> tools() {
		return tools;
	}

	public List<MineAgentMcpResource> resources() {
		return resources;
	}
}
