package com.tico.mineagent;

import com.tico.mineagent.agent.AgentToolOutput;
import com.tico.mineagent.history.AgentBlockChange;
import com.tico.mineagent.history.AgentEditRecord;
import com.tico.mineagent.mcp.McpBatchPolicy;
import com.tico.mineagent.mcp.McpHttpSecurity;
import com.tico.mineagent.mcp.McpSessionTokens;
import com.tico.mineagent.sandbox.SandboxSession;
import net.minecraft.core.BlockPos;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

final class ProjectAuditRegressionTests {
    private static int checks;
    static int run() throws Exception {
        checks = 0;
        var missingDetail = com.tico.mineagent.agent.AgentToolResult.error(
                new com.tico.mineagent.agent.AgentToolCall("capture", "mineagent_orthographic_capture", new com.google.gson.JsonObject()), null);
        check(com.google.gson.JsonParser.parseString(missingDetail.outputJson()).getAsJsonObject()
                .getAsJsonObject("content").get("error").getAsString().contains("mineagent_orthographic_capture"),
                "Message-less async failures remain actionable after MCP JSON serialization");
        check(!AgentToolOutput.error(" ").ok() && !AgentToolOutput.error(" ").content().get("error").getAsString().isBlank(),
                "Registered tools never return an empty diagnostic for a blank failure");
        var sessions = new McpSessionTokens<String>();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var first = sessions.issue(a, "A"); var second = sessions.issue(b, "B");
        check(sessions.resolve(first.token()).value().equals("A") && sessions.resolve(second.token()).value().equals("B"), "Second MCP start cannot change the first player's route");
        var replacement = sessions.issue(a, "A2");
        check(!sessions.active(first) && sessions.active(second) && sessions.active(replacement), "Token rotation revokes only its owner");
        sessions.revoke(b);
        check(sessions.resolve(second.token()) == null && sessions.size() == 1, "Disconnect revokes one capability");
        check(sessions.resolve("guess") == null && replacement.token().length() == 43, "MCP requires an unguessable capability");
        check(McpHttpSecurity.allowsHostAndOrigin("127.0.0.1:39321", null, 39321), "Native loopback MCP client accepted");
        check(!McpHttpSecurity.allowsHostAndOrigin("attacker.test:39321", null, 39321), "DNS rebinding host rejected");
        check(!McpHttpSecurity.allowsHostAndOrigin("localhost:39321", "https://attacker.test", 39321), "Cross-origin request rejected");
        check(!McpHttpSecurity.allowsHostAndOrigin("localhost:39321", "http://localhost:39322", 39321), "Other local web origins rejected");
        check(McpHttpSecurity.token(null, "token=a&token=b") == null, "Ambiguous capability rejected");
        check("header".equals(McpHttpSecurity.token("Bearer header", "token=query")), "Header capability takes precedence");
        try { McpHttpSecurity.readBody(new ByteArrayInputStream(new byte[McpHttpSecurity.MAX_BODY_BYTES + 1])); throw new AssertionError("Oversized MCP request accepted"); }
        catch (IOException expected) { checks++; }
        check(McpBatchPolicy.validate(List.of("mineagent_set_block", "mineagent_orthographic_capture"), 0) == null, "External batch captures accepted");
        check(McpBatchPolicy.validate(List.of("mineagent_set_block"), 0) != null, "External batch may not end with uncaptured edits");
        check(McpBatchPolicy.validate(List.of("mineagent_set_block", "mineagent_orthographic_capture"), 4) != null, "Cross-call capture debt enforced");
        check(McpBatchPolicy.validate(Collections.nCopies(17, "mineagent_get_sandbox"), 0) != null, "External query budget enforced");
        check(McpBatchPolicy.validate(List.of("mineagent_python_execute", "mineagent_get_sandbox"), 0) != null, "Python plan cannot bypass batch isolation");
        CompletableFuture<Integer> job = new CompletableFuture<>(); AtomicBoolean mapped = new AtomicBoolean();
        AgentToolOutput output = AgentToolOutput.deferred(job, value -> { mapped.set(true); return AgentToolOutput.ok(new com.google.gson.JsonObject()); });
        output.completion().cancel(false);
        check(job.isCancelled() && !mapped.get(), "Stopping deferred tool cancels underlying edit and never reports success");
        var failing = new CompletableFuture<Integer>();
        var failedOutput = AgentToolOutput.deferred(failing, value -> AgentToolOutput.ok(new com.google.gson.JsonObject()));
        failing.completeExceptionally(new IllegalArgumentException("bad plan"));
        check(failedOutput.completion().isCompletedExceptionally(), "Deferred failure reaches caller");
        SandboxSession sandbox = new SandboxSession();
        // Snapshot contents are irrelevant to storage accounting; one representative entry is sufficient.
        var changes = Collections.nCopies(262_144, new AgentBlockChange(null, null));
        for (int i = 0; i < 5; i++) sandbox.recordEdit(new AgentEditRecord("test" + i, changes, BlockPos.ZERO, BlockPos.ZERO, "minecraft:overworld"));
        check(sandbox.undoCount() == 4 && sandbox.retainedHistoryChanges() == SandboxSession.MAX_HISTORY_CHANGES, "Large records obey aggregate history budget");
        AgentEditRecord record = sandbox.popUndo(); sandbox.pushRedo(record);
        check(sandbox.retainedHistoryChanges() == SandboxSession.MAX_HISTORY_CHANGES && sandbox.redoCount() == 1, "Undo/redo transfer shares one history memory budget");
        var keyError = com.tico.mineagent.agent.AgentModelCatalog.refresh("openai", "test-key\nsecret-fragment").get();
        check("fallback".equals(keyError.source()) && !keyError.message().contains("secret-fragment"), "Model-list invalid header validation never echoes the key");
        var dimensionPolicy = com.tico.mineagent.sandbox.SandboxConfigStore.class.getDeclaredMethod("dimensionCompatible", String.class, com.google.gson.JsonObject.class);
        dimensionPolicy.setAccessible(true);
        var legacy = new com.google.gson.JsonObject();
        check((boolean) dimensionPolicy.invoke(null, "minecraft:overworld", legacy), "Legacy sandbox config preserves overworld compatibility");
        check(!(boolean) dimensionPolicy.invoke(null, "minecraft:the_nether", legacy), "Legacy sandbox bounds cannot cross dimensions");
        legacy.addProperty("dimension", "minecraft:the_nether");
        check((boolean) dimensionPolicy.invoke(null, "minecraft:the_nether", legacy) && !(boolean) dimensionPolicy.invoke(null, "minecraft:overworld", legacy), "Saved sandbox dimension is authoritative");
        var image = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var png = new java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(image, "png", png);
        var decode = com.tico.mineagent.design.DesignDocumentStore.class.getDeclaredMethod("decodeBoundedImage", byte[].class); decode.setAccessible(true);
        check(((java.awt.image.BufferedImage) decode.invoke(null, (Object) png.toByteArray())).getWidth() == 1, "Bounded design image decoder accepts a normal image");
        byte[] bomb = png.toByteArray(); java.nio.ByteBuffer.wrap(bomb).putInt(16, 20_000);
        var crc = new java.util.zip.CRC32(); crc.update(bomb, 12, 17); java.nio.ByteBuffer.wrap(bomb).putInt(29, (int) crc.getValue());
        try { decode.invoke(null, (Object) bomb); throw new AssertionError("Oversized compressed image accepted"); }
        catch (java.lang.reflect.InvocationTargetException expected) { check(expected.getCause() instanceof IOException, "Design image dimensions rejected before pixel allocation"); }
        return checks;
    }
    private static void check(boolean passed, String message) { checks++; if (!passed) throw new AssertionError(message); }
}
