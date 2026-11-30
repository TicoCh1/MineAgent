package com.tico.mineagent;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import com.tico.mineagent.network.CaptureImageChunkPayload;
import com.tico.mineagent.network.CaptureResultSecurity;
import com.tico.mineagent.network.CaptureTransferInbox;
import com.tico.mineagent.network.PendingClientRequests;
import com.tico.mineagent.web.WebRequestSecurity;
import com.tico.mineagent.mcp.McpCaptureDebt;
import com.tico.mineagent.mcp.McpBatchPolicy;
import com.tico.mineagent.agent.python.PythonTools;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Tests real authentication, ownership, PNG parsing and upload storage without a game world. */
public final class NetworkSecurityRegressionTests {
    private static int checks;
    public static int run() throws Exception {
        checks = 0;
        captureDebtTransitions();
        UUID owner = UUID.randomUUID(), attacker = UUID.randomUUID();
        PendingClientRequests<String> pending = new PendingClientRequests<>();
        var request = pending.register(owner, 10, "valid"::equals);
        check(!pending.complete(request.id(), attacker, "valid") && !request.future().isDone(), "another player cannot spoof a capture or sync reply");
        check(pending.complete(request.id(), owner, "valid") && request.future().join().equals("valid"), "owner can finish a matching request");
        check(!pending.complete(request.id(), owner, "valid"), "replayed reply is ignored");
        var cancelled = pending.register(owner, 10, value -> true); var other = pending.register(attacker, 10, value -> true);
        pending.cancel(owner);
        check(cancelled.future().isCancelled() && !other.future().isDone(), "disconnect cancellation affects only its owner");
        var invalid = pending.register(owner, 10, "valid"::equals);
        pending.complete(invalid.id(), owner, "wrong");
        check(invalid.future().isCompletedExceptionally(), "mismatched capture results fail the request");
        pending.clear();

        String token = WebRequestSecurity.newToken();
        check(token.length() >= 40 && !token.equals(WebRequestSecurity.newToken()), "web sessions receive independent random tokens");
        check(!WebRequestSecurity.authenticated(null, token) && !WebRequestSecurity.authenticated("Bearer wrong", token), "web APIs reject missing or incorrect bearer tokens");
        check(WebRequestSecurity.authenticated("Bearer " + token, token), "matching web bearer token authenticates");
        check(WebRequestSecurity.localAuthority("127.0.0.1:39320", "http://127.0.0.1:39320", 39320), "same-origin loopback request allowed");
        check(!WebRequestSecurity.localAuthority("evil.example:39320", null, 39320), "DNS rebinding Host rejected");
        check(!WebRequestSecurity.localAuthority("127.0.0.1:39320", "https://evil.example", 39320), "cross-origin web mutation rejected");
        check(WebRequestSecurity.readBody(new ByteArrayInputStream("{}".getBytes())).equals("{}"), "bounded request body read");
        try { WebRequestSecurity.readBody(new ByteArrayInputStream(new byte[WebRequestSecurity.MAX_BODY_BYTES + 1])); throw new AssertionError("oversized web request allowed"); }
        catch (WebRequestSecurity.BodyTooLargeException expected) { checks++; }

        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream(); ImageIO.write(image, "png", output); image.flush();
        byte[] png = output.toByteArray();
        CaptureResultSecurity.validatePng(png, 2, 2); checks++;
        try { CaptureResultSecurity.validatePng(png, 3, 2); throw new AssertionError("wrong PNG dimensions allowed"); }
        catch (java.io.IOException expected) { checks++; }
        byte[] malformed = png.clone(); malformed[0] = 0;
        try { CaptureResultSecurity.validatePng(malformed, 2, 2); throw new AssertionError("arbitrary bytes accepted as PNG"); }
        catch (java.io.IOException expected) { checks++; }

        Path directory = Files.createTempDirectory(Path.of("."), "capture-security-");
        Path arbitrary = directory.resolve("outside.png"); Files.write(arbitrary, png);
        check(!CaptureResultSecurity.isTrustedImage(arbitrary), "a local file supplied by a client is never an authorized provider attachment");
        CaptureTransferInbox inbox = new CaptureTransferInbox();
        inbox.register("gpu", 1, owner, 2, 2, directory, "minecraft:overworld");
        check(inbox.matchesDimension("gpu", 1, owner, "minecraft:overworld") && !inbox.matchesDimension("gpu", 1, owner, "minecraft:the_nether"), "capture replies cannot cross dimension boundaries");
        var first = new CaptureImageChunkPayload("gpu", 1, 0, 1, png.length, 0, java.util.Arrays.copyOfRange(png, 0, 33));
        inbox.accept(first, attacker);
        check(inbox.finish("gpu", 1, attacker, 1, "{}").isCompletedExceptionally(), "foreign player cannot finish another player's upload");
        inbox.accept(first, owner);
        try { inbox.accept(first, owner); throw new AssertionError("repeated upload chunk accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
        inbox.accept(new CaptureImageChunkPayload("gpu", 1, 0, 1, png.length, 33, java.util.Arrays.copyOfRange(png, 33, png.length)), owner);
        var paths = inbox.finish("gpu", 1, owner, 1, "{}").get(10, TimeUnit.SECONDS);
        check(paths.size() == 1 && Files.exists(Path.of(paths.getFirst())), "upload is saved under server-owned audit storage");
        check(CaptureResultSecurity.isTrustedImage(Path.of(paths.getFirst())), "only validated server upload becomes a provider attachment");
        check(Files.readAllBytes(Path.of(paths.getFirst())).length == png.length, "image bytes survive chunk assembly");
        inbox.remove("gpu", 1);
        inbox.register("gpu", 2, owner, 2, 2, directory);
        inbox.accept(new CaptureImageChunkPayload("gpu", 2, 0, 1, png.length, 0, png), owner);
        inbox.remove("gpu", 2);
        check(inbox.finish("gpu", 2, owner, 1, "{}").isCompletedExceptionally(), "cancelled upload cannot be persisted or reused");
        CaptureResultSecurity.clear();
        return checks;
    }
    private static void captureDebtTransitions() {
        JsonObject empty = json("{}");
        JsonObject preview = json("{\"preview\":true}");
        JsonObject apiPreview = json("{\"preview\":true,\"planned_operations\":0,\"operations\":[]}");
        JsonObject noOperations = json("{\"preview\":false,\"planned_operations\":0,\"results\":[]}");
        check(McpCaptureDebt.afterPython(3, preview, true, apiPreview) == 3, "API discovery preview cannot clear preceding edit capture debt");
        check(McpCaptureDebt.afterPython(2, empty, true, apiPreview) == 2, "returned preview flag also preserves capture debt");
        check(McpCaptureDebt.afterPython(3, empty, true, noOperations) == 3, "empty successful execution cannot clear preceding capture debt");
        check(McpCaptureDebt.afterPython(2, empty, true, json("{\"planned_operations\":0,\"operations\":[]}")) == 2, "legacy zero-operation plan without captures preserves debt");
        check(McpCaptureDebt.afterPython(0, empty, true, noOperations) == 0, "empty API execution does not invent edit debt");
        JsonObject captured = json("{\"planned_operations\":1,\"results\":[{\"tool\":\"mineagent_shape_generate\",\"ok\":true},{\"tool\":\"mineagent_orthographic_capture\",\"ok\":true}]}");
        check(McpCaptureDebt.afterPython(2, empty, true, captured) == 0, "proven actual successful post-edit capture clears debt");
        JsonObject afterCapture = json("{\"results\":[{\"tool\":\"mineagent_orthographic_capture\",\"ok\":true},{\"tool\":\"mineagent_copy\",\"ok\":true}]}");
        check(McpCaptureDebt.afterPython(0, empty, true, afterCapture) == 1, "a later counted operation still owes capture after an earlier image");
        check(McpCaptureDebt.afterPython(2, empty, true, json("{\"results\":[{\"tool\":\"mineagent_copy\",\"ok\":true}]}")) == 3, "returned uncaptured operations increase existing debt");
        check(McpCaptureDebt.afterPython(1, empty, true, json("{\"planned_operations\":1,\"operations\":[{\"name\":\"mineagent_orthographic_capture\"}]}")) == 4, "planned capture without returned execution cannot clear debt");
        check(McpCaptureDebt.afterPython(0, empty, false, captured) == 4, "failed outer plan cannot assume its earlier successful capture covered later partial work");
        check(McpCaptureDebt.afterPython(1, preview, false, apiPreview) == 4, "failed Python requests retain conservative capture requirement");
        check(McpCaptureDebt.afterPython(0, empty, true, json("{\"results\":[{\"tool\":\"mineagent_orthographic_capture\",\"ok\":false}]}")) == 4, "failed actual capture does not discharge debt");
        check(McpCaptureDebt.afterPython(2, empty, true, json("{\"results\":[{\"tool\":\"mineagent_get_sandbox\",\"ok\":true}]}")) == 2, "queries are not capture acknowledgements");
        check(McpCaptureDebt.afterPython(0, empty, true, json("{\"planned_operations\":1,\"results\":[]}")) == 4, "missing operation evidence in a nonempty executed plan requires observation");
        check(McpCaptureDebt.afterPython(2, empty, true, json("{\"results\":[{}]}")) == 4, "malformed results cannot spoof successful capture");
        check(McpBatchPolicy.validate(java.util.List.of(PythonTools.EXECUTE), 3) != null, "existing Python precondition also rejects calls with outstanding capture debt");
    }
    private static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
}
