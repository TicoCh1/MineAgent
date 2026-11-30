package com.tico.mineagent.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tico.mineagent.agent.AgentCredentials;
import com.tico.mineagent.agent.AgentProviderType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Pure routing policy: no world access and no persisted API keys. */
public final class AgentRoutingPolicy {
    private AgentPipeline defaultPipeline = AgentPipeline.PLAYER_CONFIGURED;
    private String defaultProfile = "";
    private boolean hostToolsEnabled;
    private int maxConcurrentAgents = 4;
    private int maxAgentsPerProfile = 2;
    private long sequence;
    private long globalRevision;
    private final Map<String, Profile> profiles = new LinkedHashMap<>();
    private final Map<UUID, Route> routes = new LinkedHashMap<>();
    private final Map<UUID, Long> revisions = new LinkedHashMap<>();

    public AgentRoutingPolicy() {
        profiles.put("openai", new Profile("openai", AgentProviderType.OPENAI, "", "OPENAI_API_KEY", "MINEAGENT_OPENAI_MODEL"));
        profiles.put("claude", new Profile("claude", AgentProviderType.CLAUDE, "", "ANTHROPIC_API_KEY", "MINEAGENT_CLAUDE_MODEL"));
    }

    public synchronized Route route(UUID playerId) {
        return routes.getOrDefault(playerId, new Route(defaultPipeline, defaultProfile));
    }
    public synchronized Route defaultRoute() { return new Route(defaultPipeline, defaultProfile); }
    public synchronized long revision(UUID playerId) { return Math.max(globalRevision, revisions.getOrDefault(playerId, 0L)); }
    public synchronized boolean hostToolsEnabled() { return hostToolsEnabled; }
    public synchronized int maxConcurrentAgents() { return maxConcurrentAgents; }
    public synchronized int maxAgentsPerProfile() { return maxAgentsPerProfile; }
    public synchronized void setHostToolsEnabled(boolean enabled) { hostToolsEnabled = enabled; changed(); }
    public synchronized void setLimits(int total, int perProfile) {
        if (total < 1 || total > 8 || perProfile < 1 || perProfile > total) throw new IllegalArgumentException("Agent limits require 1 <= per-profile <= total <= 8.");
        maxConcurrentAgents = total; maxAgentsPerProfile = perProfile; changed();
    }
    public synchronized void setDefault(AgentPipeline pipeline, String profile) {
        String validated = validateRoute(pipeline, profile);
        defaultPipeline = pipeline; defaultProfile = validated; changed();
    }
    public synchronized void setRoute(UUID playerId, AgentPipeline pipeline, String profile) {
        routes.put(playerId, new Route(pipeline, validateRoute(pipeline, profile)));
        revisions.put(playerId, ++sequence);
    }
    public synchronized void removeRoute(UUID playerId) { routes.remove(playerId); revisions.put(playerId, ++sequence); }
    public synchronized void putProfile(Profile profile) { profiles.put(profile.id(), profile); changed(); }
    private void changed() { globalRevision = ++sequence; }
    private String validateRoute(AgentPipeline pipeline, String profile) {
        if (pipeline == null) throw new IllegalArgumentException("Agent pipeline is required.");
        if (pipeline == AgentPipeline.PLAYER_CONFIGURED) return "";
        if (!profiles.containsKey(profile)) throw new IllegalArgumentException("Unknown server provider profile: " + profile);
        return profile;
    }

    public synchronized Optional<AgentCredentials> resolve(UUID playerId, AgentProviderType requestedProvider,
            AgentCredentials personal, boolean integratedServer, Function<String, String> environment) {
        Route route = route(playerId);
        if (route.pipeline() == AgentPipeline.SERVER_MANAGED) {
            Profile profile = profiles.get(route.profile());
            if (profile == null || (requestedProvider != null && requestedProvider != profile.provider())) return Optional.empty();
            return profile.resolve(environment);
        }
        if (personal != null && (requestedProvider == null || personal.provider() == requestedProvider)) return Optional.of(personal);
        // A dedicated server's environment belongs to its administrator, never to unassigned players.
        if (!integratedServer) return Optional.empty();
        if (requestedProvider != null) return profiles.get(requestedProvider.id()).resolve(environment);
        Optional<AgentCredentials> openai = profiles.get("openai").resolve(environment);
        return openai.isPresent() ? openai : profiles.get("claude").resolve(environment);
    }

    public synchronized JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("version", 1);
        json.addProperty("default_pipeline", defaultPipeline.id());
        json.addProperty("default_profile", defaultProfile);
        json.addProperty("host_tools_enabled", hostToolsEnabled);
        json.addProperty("max_concurrent_agents", maxConcurrentAgents);
        json.addProperty("max_agents_per_profile", maxAgentsPerProfile);
        JsonObject profileJson = new JsonObject();
        for (Profile profile : profiles.values()) {
            JsonObject value = new JsonObject();
            value.addProperty("provider", profile.provider().id());
            value.addProperty("model", profile.model());
            value.addProperty("api_key_environment", profile.apiKeyEnvironment());
            value.addProperty("model_environment", profile.modelEnvironment());
            profileJson.add(profile.id(), value);
        }
        json.add("profiles", profileJson);
        JsonObject routeJson = new JsonObject();
        for (Map.Entry<UUID, Route> entry : routes.entrySet()) {
            JsonObject value = new JsonObject();
            value.addProperty("pipeline", entry.getValue().pipeline().id());
            value.addProperty("profile", entry.getValue().profile());
            routeJson.add(entry.getKey().toString(), value);
        }
        json.add("players", routeJson);
        return json;
    }

    public static AgentRoutingPolicy fromJson(JsonObject json) {
        if (!json.has("version") || json.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unsupported MineAgent server routing version.");
        AgentRoutingPolicy policy = new AgentRoutingPolicy();
        if (json.has("api_key")) throw new IllegalArgumentException("Server routing files must reference environment variables, never API keys.");
        if (json.has("profiles")) for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("profiles").entrySet()) {
            JsonObject profile = entry.getValue().getAsJsonObject();
            if (profile.has("api_key")) throw new IllegalArgumentException("Provider profiles must reference environment variables, never API keys.");
            AgentProviderType provider = AgentProviderType.byId(string(profile, "provider", ""));
            policy.putProfile(new Profile(entry.getKey(), provider, string(profile, "model", ""), string(profile, "api_key_environment", ""), string(profile, "model_environment", "")));
        }
        policy.setDefault(AgentPipeline.byId(string(json, "default_pipeline", "player_configured")), string(json, "default_profile", ""));
        policy.setHostToolsEnabled(json.has("host_tools_enabled") && json.get("host_tools_enabled").getAsBoolean());
        policy.setLimits(json.has("max_concurrent_agents") ? json.get("max_concurrent_agents").getAsInt() : 4,
                json.has("max_agents_per_profile") ? json.get("max_agents_per_profile").getAsInt() : 2);
        if (json.has("players")) for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("players").entrySet()) {
            JsonObject route = entry.getValue().getAsJsonObject();
            policy.setRoute(UUID.fromString(entry.getKey()), AgentPipeline.byId(string(route, "pipeline", "")), string(route, "profile", ""));
        }
        return policy;
    }
    private static String string(JsonObject object, String key, String fallback) { return object.has(key) ? object.get(key).getAsString() : fallback; }

    public record Route(AgentPipeline pipeline, String profile) {
        public String summary() { return pipeline.id() + (pipeline == AgentPipeline.SERVER_MANAGED ? " / " + profile : ""); }
    }
    public record Profile(String id, AgentProviderType provider, String model, String apiKeyEnvironment, String modelEnvironment) {
        public Profile {
            if (id == null || !id.matches("[a-z0-9_-]{1,64}")) throw new IllegalArgumentException("Profile ids require 1-64 lowercase letters, digits, underscores or hyphens.");
            if (provider == null) throw new IllegalArgumentException("Provider must be openai or claude.");
            model = model == null ? "" : model.trim();
            apiKeyEnvironment = validateEnvironmentName(apiKeyEnvironment, false);
            modelEnvironment = validateEnvironmentName(modelEnvironment, true);
            if (model.isBlank() && modelEnvironment.isBlank()) throw new IllegalArgumentException("A model or model environment variable is required.");
        }
        private static String validateEnvironmentName(String value, boolean optional) {
            String name = value == null ? "" : value.trim();
            if (optional && name.isBlank()) return "";
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")) throw new IllegalArgumentException("Invalid environment variable name.");
            return name;
        }
        Optional<AgentCredentials> resolve(Function<String, String> environment) {
            String key = environment.apply(apiKeyEnvironment);
            String chosenModel = model.isBlank() ? environment.apply(modelEnvironment) : model;
            if (key == null || key.isBlank() || chosenModel == null || chosenModel.isBlank()) return Optional.empty();
            return Optional.of(new AgentCredentials(provider, chosenModel.trim(), key.trim()));
        }
    }
}
