package com.tico.mineagent.server;

import java.util.Locale;

/** Hosting location (internal/external) and credential ownership are separate choices. */
public enum AgentPipeline {
    PLAYER_CONFIGURED("player_configured"),
    SERVER_MANAGED("server_managed");

    private final String id;
    AgentPipeline(String id) { this.id = id; }
    public String id() { return id; }
    public static AgentPipeline byId(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (AgentPipeline pipeline : values()) if (pipeline.id.equals(normalized)) return pipeline;
        throw new IllegalArgumentException("Unknown agent pipeline: " + value);
    }
}
