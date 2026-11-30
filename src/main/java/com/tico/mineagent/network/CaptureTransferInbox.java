package com.tico.mineagent.network;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.gson.JsonObject;

/** Bounded, owner-scoped upload assembly; disk IO and PNG decoding never run on the server tick. */
public final class CaptureTransferInbox {
    private static final int GLOBAL_BYTE_BUDGET = 64 * 1024 * 1024;
    private final AtomicInteger reservedBytes = new AtomicInteger();
    private final ConcurrentHashMap<Key, Upload> uploads = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), task -> { Thread thread = new Thread(task, "MineAgent PNG upload"); thread.setDaemon(true); return thread; });

    public void register(String kind, int requestId, UUID owner, int width, int height, Path runDirectory) {
        register(kind, requestId, owner, width, height, runDirectory, "");
    }
    public void register(String kind, int requestId, UUID owner, int width, int height, Path runDirectory, String dimension) {
        Upload upload = new Upload(owner, width, height, runDirectory, kind, requestId, dimension);
        if (uploads.putIfAbsent(new Key(kind, requestId), upload) != null) throw new IllegalStateException("Capture request is already registered.");
    }

    public boolean matchesDimension(String kind, int requestId, UUID owner, String dimension) {
        Upload upload = uploads.get(new Key(kind, requestId));
        return upload != null && !upload.closed && upload.owner.equals(owner) && (upload.dimension.isBlank() || upload.dimension.equals(dimension));
    }

    public void accept(CaptureImageChunkPayload chunk, UUID owner) {
        Upload upload = uploads.get(new Key(chunk.kind(), chunk.requestId()));
        if (upload == null || !upload.owner.equals(owner)) return;
        synchronized (upload) {
            if (upload.closed || upload.finishing) return;
            if (upload.imageCount != 0 && upload.imageCount != chunk.imageCount()) throw new IllegalArgumentException("Capture image count changed during upload.");
            upload.imageCount = chunk.imageCount();
            int index = chunk.imageIndex();
            if (upload.images[index] == null) {
                if (chunk.offset() != 0 || (long) upload.reserved + chunk.imageLength() > CaptureImageChunkPayload.MAX_TOTAL_BYTES)
                    throw new IllegalArgumentException("Capture upload exceeds the request byte budget or starts at an invalid offset.");
                reserve(chunk.imageLength());
                upload.reserved += chunk.imageLength();
                upload.images[index] = new byte[chunk.imageLength()];
            }
            if (upload.images[index].length != chunk.imageLength() || upload.offsets[index] != chunk.offset())
                throw new IllegalArgumentException("Capture upload chunks must be contiguous and unrepeated.");
            System.arraycopy(chunk.bytes(), 0, upload.images[index], chunk.offset(), chunk.bytes().length);
            upload.offsets[index] += chunk.bytes().length;
        }
    }

    public CompletableFuture<List<String>> finish(String kind, int requestId, UUID owner, int expectedImages, String metadataJson) {
        Upload upload = uploads.get(new Key(kind, requestId));
        if (upload == null || !upload.owner.equals(owner)) return CompletableFuture.failedFuture(new IllegalArgumentException("No capture upload belongs to this player."));
        synchronized (upload) {
            if (upload.closed || upload.finishing || upload.imageCount < 1 || (expectedImages > 0 && upload.imageCount != expectedImages))
                return CompletableFuture.failedFuture(new IllegalArgumentException("Capture result has no complete image upload."));
            for (int i = 0; i < upload.imageCount; i++) if (upload.images[i] == null || upload.offsets[i] != upload.images[i].length)
                return CompletableFuture.failedFuture(new IllegalArgumentException("Capture PNG upload is incomplete."));
            upload.finishing = true;
        }
        CompletableFuture<List<String>> result = new CompletableFuture<>();
        try {
            worker.execute(() -> {
                try { result.complete(save(upload, metadataJson)); }
                catch (Exception exception) { result.completeExceptionally(exception); }
                finally { release(upload); }
            });
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            synchronized (upload) { upload.finishing = false; }
            result.completeExceptionally(new IllegalStateException("Capture image worker queue is full."));
        }
        return result;
    }

    private List<String> save(Upload upload, String metadataJson) throws IOException {
        byte[][] images;
        synchronized (upload) {
            if (upload.closed) throw new IOException("Capture upload was cancelled.");
            images = upload.images.clone();
        }
        for (int i = 0; i < upload.imageCount; i++) {
            if (upload.closed) throw new IOException("Capture upload was cancelled.");
            CaptureResultSecurity.validatePng(images[i], upload.width, upload.height);
        }
            Path base = upload.runDirectory.toAbsolutePath().normalize().resolve("mineagent-logs/captures/transfers");
            Files.createDirectories(base);
            Path realBase = base.toRealPath();
            Path directory = realBase.resolve(upload.owner.toString()).resolve(upload.kind + "-" + upload.requestId + "-" + UUID.randomUUID());
            Files.createDirectories(directory);
            if (!directory.toRealPath().startsWith(realBase)) throw new IOException("Capture directory escaped the audit root.");
            List<String> paths = new ArrayList<>();
            for (int i = 0; i < upload.imageCount; i++) {
                if (upload.closed) throw new IOException("Capture upload was cancelled.");
                Path path = directory.resolve("image-" + i + ".png");
                Files.write(path, images[i], StandardOpenOption.CREATE_NEW);
                Path realPath = path.toRealPath();
                synchronized (upload) {
                    if (upload.closed) throw new IOException("Capture upload was cancelled.");
                    CaptureResultSecurity.trust(realPath, upload.owner);
                }
                paths.add(realPath.toString());
            }
            JsonObject audit = new JsonObject();
            audit.addProperty("time", Instant.now().toString()); audit.addProperty("player_uuid", upload.owner.toString());
            audit.addProperty("kind", upload.kind); audit.addProperty("request_id", upload.requestId);
            audit.addProperty("dimension", upload.dimension);
            audit.addProperty("width", upload.width); audit.addProperty("height", upload.height); audit.addProperty("image_count", upload.imageCount);
            // Client metadata is retained as data; its filesystem paths are never followed.
            audit.addProperty("client_metadata_json", metadataJson);
            com.google.gson.JsonArray imagePaths = new com.google.gson.JsonArray(); paths.forEach(imagePaths::add); audit.add("paths", imagePaths);
            synchronized (CaptureTransferInbox.class) {
                Files.writeString(realBase.resolve(upload.owner.toString()).resolve("captures.jsonl"), audit + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            if (upload.closed) throw new IOException("Capture upload was cancelled.");
            return List.copyOf(paths);
    }

    public void remove(String kind, int id) {
        Upload upload = uploads.remove(new Key(kind, id));
        if (upload != null) synchronized (upload) {
            upload.closed = true;
            if (!upload.finishing) release(upload);
        }
    }
    private void release(Upload upload) {
        synchronized (upload) {
            reservedBytes.addAndGet(-upload.reserved); upload.reserved = 0;
            java.util.Arrays.fill(upload.images, null);
        }
    }
    public void clear() { uploads.keySet().forEach(key -> remove(key.kind(), key.id())); }
    private void reserve(int count) {
        int current;
        do { current = reservedBytes.get(); if ((long) current + count > GLOBAL_BYTE_BUDGET) throw new IllegalArgumentException("Server capture upload memory budget is full."); }
        while (!reservedBytes.compareAndSet(current, current + count));
    }
    private record Key(String kind, int id) {}
    private static final class Upload {
        final UUID owner; final int width, height, requestId; final Path runDirectory; final String kind, dimension;
        final byte[][] images = new byte[CaptureImageChunkPayload.MAX_IMAGES][];
        final int[] offsets = new int[CaptureImageChunkPayload.MAX_IMAGES];
        int imageCount, reserved; boolean finishing; volatile boolean closed;
        Upload(UUID owner, int width, int height, Path directory, String kind, int id, String dimension) { this.owner = owner; this.width = width; this.height = height; runDirectory = directory; this.kind = kind; requestId = id; this.dimension = dimension; }
    }
}
