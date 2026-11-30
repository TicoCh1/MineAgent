package com.tico.mineagent.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import com.tico.mineagent.MineAgent;

/** Advertised S2C capability: this client implements bounded PNG upload protocol v1. */
public record CaptureUploadReadyPayload() implements CustomPacketPayload {
    public static final Type<CaptureUploadReadyPayload> ID = new Type<>(ResourceLocation.fromNamespaceAndPath(MineAgent.MOD_ID, "capture_upload_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CaptureUploadReadyPayload> CODEC = StreamCodec.unit(new CaptureUploadReadyPayload());
    @Override public Type<? extends CustomPacketPayload> type() { return ID; }
}
