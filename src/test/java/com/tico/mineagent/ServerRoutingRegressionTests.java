package com.tico.mineagent;

import com.google.gson.JsonObject;
import com.tico.mineagent.agent.AgentCredentials;
import com.tico.mineagent.agent.AgentProviderType;
import com.tico.mineagent.server.AgentPipeline;
import com.tico.mineagent.server.AgentRoutingPolicy;

import java.util.Map;
import java.util.UUID;

final class ServerRoutingRegressionTests {
    private static int checks;
    static int run() {
        AgentRoutingPolicy policy = new AgentRoutingPolicy();
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
        Map<String, String> environment = Map.of("OPENAI_API_KEY", "server-secret", "MINEAGENT_OPENAI_MODEL", "server-model",
                "ANTHROPIC_API_KEY", "claude-secret", "MINEAGENT_CLAUDE_MODEL", "claude-model");
        AgentCredentials aliceKey = new AgentCredentials(AgentProviderType.OPENAI, "alice-model", "alice-secret");
        check(policy.resolve(alice, null, null, false, environment::get).isEmpty(), "Unassigned dedicated players cannot spend server credentials");
        check(policy.resolve(alice, null, aliceKey, false, environment::get).orElseThrow().apiKey().equals("alice-secret"), "Dedicated personal route resolves only its owner credentials");
        check(policy.resolve(bob, null, null, false, environment::get).isEmpty(), "Another UUID cannot resolve Alice's credentials");
        check(policy.resolve(alice, AgentProviderType.CLAUDE, aliceKey, false, environment::get).isEmpty(), "Personal provider override never falls back to shared server key");
        check(policy.resolve(alice, null, null, true, environment::get).orElseThrow().model().equals("server-model"), "Integrated-server environment fallback remains available");
        long aliceRevision = policy.revision(alice), bobRevision = policy.revision(bob);
        policy.setRoute(alice, AgentPipeline.SERVER_MANAGED, "openai");
        check(policy.revision(alice) > aliceRevision && policy.revision(bob) == bobRevision, "Per-player reroute does not revoke unrelated UUID");
        check(policy.resolve(alice, null, aliceKey, false, environment::get).orElseThrow().apiKey().equals("server-secret"), "Server-managed route ignores supplied personal key");
        check(policy.resolve(alice, AgentProviderType.CLAUDE, aliceKey, false, environment::get).isEmpty(), "Player cannot switch away from assigned server profile");
        policy.setRoute(bob, AgentPipeline.SERVER_MANAGED, "claude");
        check(policy.resolve(bob, null, null, false, environment::get).orElseThrow().apiKey().equals("claude-secret"), "Two players route to separate configured providers");
        check(policy.resolve(alice, null, aliceKey, false, name -> null).isEmpty(), "Missing managed environment fails without personal-key fallback");
        long beforeProfile = policy.revision(alice);
        policy.putProfile(new AgentRoutingPolicy.Profile("openai", AgentProviderType.OPENAI, "admin-model", "OPENAI_API_KEY", ""));
        check(policy.revision(alice) > beforeProfile, "Profile updates revoke in-flight route snapshot");
        check(policy.resolve(alice, null, null, false, environment::get).orElseThrow().model().equals("admin-model"), "Managed profile refresh applies administrator model");
        JsonObject serialized = policy.toJson();
        String serializedText = serialized.toString();
        check(!serializedText.contains("server-secret") && !serializedText.contains("alice-secret"), "Routing persistence never stores resolved API keys");
        check(!aliceKey.toString().contains("alice-secret"), "Credential accidental logging is redacted");
        reject(() -> new AgentCredentials(AgentProviderType.OPENAI, "model", "secret\nheader"));
        reject(() -> new AgentCredentials(AgentProviderType.OPENAI, "model", "secret🔑"));
        reject(() -> new AgentCredentials(AgentProviderType.OPENAI, "model".repeat(100), "secret"));
        AgentRoutingPolicy restored = AgentRoutingPolicy.fromJson(serialized);
        check(restored.route(alice).summary().equals(policy.route(alice).summary()), "UUID route survives configuration round trip");
        check(restored.resolve(bob, null, null, false, environment::get).orElseThrow().provider() == AgentProviderType.CLAUDE, "Provider ownership survives persistence");
        policy.setDefault(AgentPipeline.SERVER_MANAGED, "openai");
        check(policy.route(UUID.randomUUID()).pipeline() == AgentPipeline.SERVER_MANAGED, "Default managed pipeline routes new players");
        reject(() -> policy.setDefault(AgentPipeline.SERVER_MANAGED, "missing"));
        check(policy.defaultRoute().profile().equals("openai"), "Invalid default update is atomic");
        policy.setRoute(alice, AgentPipeline.PLAYER_CONFIGURED, "openai");
        check(policy.route(alice).profile().isEmpty(), "Personal route cannot retain server profile identity");
        policy.removeRoute(alice);
        check(policy.route(alice).pipeline() == AgentPipeline.SERVER_MANAGED, "Route reset deliberately inherits server default");
        reject(() -> policy.setLimits(9, 1));
        reject(() -> policy.setLimits(2, 3));
        reject(() -> policy.setRoute(alice, AgentPipeline.SERVER_MANAGED, "missing"));
        reject(() -> new AgentRoutingPolicy.Profile("bad profile", AgentProviderType.OPENAI, "model", "OPENAI_API_KEY", ""));
        reject(() -> new AgentRoutingPolicy.Profile("bad", AgentProviderType.OPENAI, "model", "$(secret)", ""));
        JsonObject withSecret = policy.toJson();
        withSecret.getAsJsonObject("profiles").getAsJsonObject("openai").addProperty("api_key", "do-not-persist");
        reject(() -> AgentRoutingPolicy.fromJson(withSecret));
        return checks;
    }
    private static void check(boolean valid, String message) { checks++; if (!valid) throw new AssertionError(message); }
    private static void reject(Runnable action) {
        checks++; try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Invalid routing configuration was accepted");
    }
}
