package com.tico.mineagent.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import com.tico.mineagent.MineAgent;

/** C2S PNG bytes. No client filesystem path is ever trusted by the server. */
public record CaptureImageChunkPayload(String kind, int requestId, int imageIndex, int imageCount,
        int imageLength, int offset, byte[] bytes) implements CustomPacketPayload {
    public static final int MAX_CHUNK_BYTES = 24 * 1024;
    public static final int MAX_IMAGES = 4;
    public static final int MAX_TOTAL_BYTES = 16 * 1024 * 1024;
    public static final Type<CaptureImageChunkPayload> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MineAgent.MOD_ID, "capture_image_chunk"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CaptureImageChunkPayload> CODEC = StreamCodec.of(CaptureImageChunkPayload::write, CaptureImageChunkPayload::read);

    public CaptureImageChunkPayload {
        if (!("raycast".equals(kind) || "gpu".equals(kind)) || requestId <= 0
                || imageCount < 1 || imageCount > MAX_IMAGES || imageIndex < 0 || imageIndex >= imageCount
                || imageLength < 33 || imageLength > MAX_TOTAL_BYTES || offset < 0
                || bytes == null || bytes.length < 1 || bytes.length > MAX_CHUNK_BYTES
                || (long) offset + bytes.length > imageLength) throw new IllegalArgumentException("Invalid capture image chunk.");
        bytes = bytes.clone();
    }
    @Override public Type<? extends CustomPacketPayload> type() { return ID; }
    private static void write(RegistryFriendlyByteBuf b, CaptureImageChunkPayload p) {
        b.writeUtf(p.kind, 8); b.writeInt(p.requestId); b.writeInt(p.imageIndex); b.writeInt(p.imageCount);
        b.writeInt(p.imageLength); b.writeInt(p.offset); b.writeByteArray(p.bytes);
    }
    private static CaptureImageChunkPayload read(RegistryFriendlyByteBuf b) {
        return new CaptureImageChunkPayload(b.readUtf(8), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readByteArray(MAX_CHUNK_BYTES));
    }
}
