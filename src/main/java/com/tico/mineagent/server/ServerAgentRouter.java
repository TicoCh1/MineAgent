package com.tico.mineagent.server;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.tico.mineagent.MineAgent;
import com.tico.mineagent.agent.AgentCredentials;
import com.tico.mineagent.agent.AgentProviderType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;

public final class ServerAgentRouter {
    private static volatile AgentRoutingPolicy policy = new AgentRoutingPolicy();
    private static volatile String configurationError = "";
    private ServerAgentRouter() { }

    public static void initialize(MinecraftServer server) {
        policy = new AgentRoutingPolicy();
        configurationError = "";
        Path path = configPath();
        try {
            if (Files.isRegularFile(path)) {
                if (Files.size(path) > 1_048_576) throw new IOException("Routing configuration exceeds 1 MiB.");
                policy = AgentRoutingPolicy.fromJson(JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject());
            } else save();
        } catch (Exception exception) {
            configurationError = "MineAgent server routing configuration is invalid; ask an operator to repair config/mineagent-server.json.";
            MineAgent.LOGGER.error("{} Cause: {}", configurationError, exception.getClass().getSimpleName());
        }
    }
    public static void clearAll() { policy = new AgentRoutingPolicy(); configurationError = ""; }
    public static AgentPipeline pipeline(ServerPlayer player) { return policy.route(player.getUUID()).pipeline(); }
    public static AgentRoutingPolicy.Route route(UUID id) { return policy.route(id); }
    public static long revision(UUID id) { return policy.revision(id); }
    public static boolean hostToolsEnabled() { return policy.hostToolsEnabled(); }
    public static int maxConcurrentAgents() { return policy.maxConcurrentAgents(); }
    public static int maxAgentsPerProfile() { return policy.maxAgentsPerProfile(); }
    public static String summary(ServerPlayer player) { return policy.route(player.getUUID()).summary(); }
    /** UI receives provider metadata only; resolved credentials never leave this method. */
    public static RouteState routeState(ServerPlayer player) {
        AgentRoutingPolicy.Route route = policy.route(player.getUUID());
        Optional<AgentCredentials> credentials = Optional.empty();
        if (com.tico.mineagent.permission.MineAgentPermissions.canBuild(player) && configurationError.isBlank()) {
            try { credentials = resolve(player, null, com.tico.mineagent.agent.AgentConfigStore.configured(player).orElse(null)); }
            catch (IllegalArgumentException ignored) { /* Invalid server environment is unconfigured, never returned verbatim. */ }
        }
        return new RouteState(route.pipeline().id(), route.profile(), credentials.map(value -> value.provider().id()).orElse(""),
                credentials.map(AgentCredentials::model).orElse(""), credentials.isPresent());
    }
    public record RouteState(String pipeline, String profile, String provider, String model, boolean configured) { }
    public static String serverSummary() {
        return "default=" + policy.defaultRoute().summary() + "; total agents=" + policy.maxConcurrentAgents()
                + "; agents/profile=" + policy.maxAgentsPerProfile() + "; host tools=" + policy.hostToolsEnabled()
                + (configurationError.isBlank() ? "" : "; " + configurationError);
    }
    public static Optional<AgentCredentials> resolve(ServerPlayer player, AgentProviderType requested, AgentCredentials personal) {
        if (!configurationError.isBlank()) throw new IllegalStateException(configurationError);
        return policy.resolve(player.getUUID(), requested, personal, !player.level().getServer().isDedicatedServer(), System::getenv);
    }
    public static void setRoute(UUID id, AgentPipeline pipeline, String profile) throws IOException { policy.setRoute(id, pipeline, profile); save(); }
    public static void clearRoute(UUID id) throws IOException { policy.removeRoute(id); save(); }
    public static void setDefault(AgentPipeline pipeline, String profile) throws IOException { policy.setDefault(pipeline, profile); save(); }
    public static void putProfile(AgentRoutingPolicy.Profile profile) throws IOException { policy.putProfile(profile); save(); }
    public static void setLimits(int total, int perProfile) throws IOException { policy.setLimits(total, perProfile); save(); }
    public static void setHostToolsEnabled(boolean enabled) throws IOException { policy.setHostToolsEnabled(enabled); save(); }
    private static Path configPath() { return FabricLoader.getInstance().getConfigDir().resolve("mineagent-server.json"); }
    private static synchronized void save() throws IOException {
        Path path = configPath();
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "mineagent-server-", ".tmp");
        try {
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(policy.toJson()) + System.lineSeparator(), StandardCharsets.UTF_8);
            try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException ignored) { Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING); }
            configurationError = "";
        } finally { Files.deleteIfExists(temporary); }
    }
}
