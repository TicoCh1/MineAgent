package com.tico.mineagent.client.capture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import com.tico.mineagent.client.util.ClientDeferredTasks;
import com.tico.mineagent.network.CaptureImageChunkPayload;
import com.tico.mineagent.network.GpuCaptureResultPayload;
import com.tico.mineagent.network.RaycastResultPayload;

/** Sends saved capture PNGs at a bounded cadence; reconnects cannot send an old world's results. */
public final class ClientCaptureUpload {
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), task -> { Thread thread = new Thread(task, "MineAgent PNG upload client"); thread.setDaemon(true); return thread; });
    private ClientCaptureUpload() {}

    public static void send(RaycastResultPayload result) {
        RaycastResultPayload success = new RaycastResultPayload(result.requestId(), true, result.mode(), result.resolution(), result.fovDegrees(), result.durationMillis(), result.hitPixels(), result.airPixels(), result.outOfSandboxPixels(), result.cameraX(), result.cameraY(), result.cameraZ(), result.message(), "");
        RaycastResultPayload failure = new RaycastResultPayload(result.requestId(), false, result.mode(), result.resolution(), result.fovDegrees(), 0, 0, 0, 0, 0, 0, 0, "Capture PNG upload failed or exceeded its size limit.", "");
        send("raycast", result.requestId(), result.localFiles().lines().filter(line -> !line.isBlank()).toList(), success, failure);
    }
    public static void send(GpuCaptureResultPayload result) {
        GpuCaptureResultPayload success = new GpuCaptureResultPayload(result.requestId(), true, result.captureType(), result.width(), result.height(), result.fovDegrees(), result.durationMillis(), result.imageCount(), result.labels(), result.message(), "", result.metadataJson());
        GpuCaptureResultPayload failure = new GpuCaptureResultPayload(result.requestId(), false, result.captureType(), result.width(), result.height(), result.fovDegrees(), 0, 0, "", "Capture PNG upload failed or exceeded its size limit.", "");
        send("gpu", result.requestId(), result.localFiles().lines().filter(line -> !line.isBlank()).toList(), success, failure);
    }

    private static void send(String kind, int id, List<String> files, CustomPacketPayload success, CustomPacketPayload failure) {
        Minecraft client = Minecraft.getInstance();
        var connection = client.getConnection();
        if (connection == null) return;
        Path captureRoot = client.gameDirectory.toPath().resolve("mineagent-logs/captures");
        CompletableFuture<List<byte[]>> pending;
        try { pending = CompletableFuture.supplyAsync(() -> read(files, captureRoot), IO); }
        catch (java.util.concurrent.RejectedExecutionException exception) { ClientPlayNetworking.send(failure); return; }
        pending.whenComplete((images, error) -> client.execute(() -> {
            if (client.getConnection() != connection) return;
            if (error != null || !ClientPlayNetworking.canSend(CaptureImageChunkPayload.ID)) { ClientPlayNetworking.send(failure); return; }
            transmit(client, connection, kind, id, images, 0, 0, success);
        }));
    }

    private static List<byte[]> read(List<String> files, Path captureRoot) {
        try {
            if (files.isEmpty() || files.size() > CaptureImageChunkPayload.MAX_IMAGES) throw new IllegalArgumentException("Invalid capture image count.");
            Path realRoot = captureRoot.toRealPath();
            List<byte[]> images = new ArrayList<>(); long total = 0;
            for (String file : files) {
                Path path = Path.of(file).toAbsolutePath().normalize();
                if (!path.toRealPath().startsWith(realRoot) || !path.getFileName().toString().endsWith(".png")) throw new IllegalArgumentException("Only saved capture PNGs can be uploaded.");
                long length = Files.size(path); total += length;
                if (length < 33 || total > CaptureImageChunkPayload.MAX_TOTAL_BYTES) throw new IllegalArgumentException("Capture upload exceeds its byte budget.");
                try (var input = Files.newInputStream(path)) {
                    byte[] bytes = input.readNBytes((int) length + 1);
                    if (bytes.length != length) throw new IllegalArgumentException("Capture file changed during upload.");
                    images.add(bytes);
                }
            }
            return List.copyOf(images);
        } catch (Exception exception) { throw new java.util.concurrent.CompletionException(exception); }
    }

    private static void transmit(Minecraft client, Object connection, String kind, int id, List<byte[]> images, int imageIndex, int offset, CustomPacketPayload success) {
        if (client.getConnection() != connection || !ClientPlayNetworking.canSend(CaptureImageChunkPayload.ID)) return;
        int index = imageIndex, position = offset;
        for (int count = 0; count < 4 && index < images.size(); count++) {
            byte[] bytes = images.get(index);
            int end = Math.min(bytes.length, position + CaptureImageChunkPayload.MAX_CHUNK_BYTES);
            ClientPlayNetworking.send(new CaptureImageChunkPayload(kind, id, index, images.size(), bytes.length, position, java.util.Arrays.copyOfRange(bytes, position, end)));
            position = end;
            if (position == bytes.length) { index++; position = 0; }
        }
        if (index == images.size()) { ClientPlayNetworking.send(success); return; }
        int nextIndex = index, nextOffset = position;
        ClientDeferredTasks.afterClientTicks(1, () -> transmit(client, connection, kind, id, images, nextIndex, nextOffset, success));
    }
}
