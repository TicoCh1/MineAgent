package com.tico.mineagent.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import com.tico.mineagent.MineAgent;

/** XYZ is the camera position for perspective, or the look-at target for orthographic. */
public record GpuCaptureRequestPayload(int requestId, String captureType, int width, int height,
        double fovDegrees, double cameraX, double cameraY, double cameraZ,
        float yawDegrees, float pitchDegrees, double viewHeight, String optionsJson) implements CustomPacketPayload {
    public static final String PERSPECTIVE = "virtual_camera";
    public static final String ORTHOGRAPHIC = "orthographic";
    public static final ResourceLocation PAYLOAD_ID = ResourceLocation.fromNamespaceAndPath(MineAgent.MOD_ID, "gpu_capture_request");
    public static final Type<GpuCaptureRequestPayload> ID = new Type<>(PAYLOAD_ID);
    public static final StreamCodec<RegistryFriendlyByteBuf, GpuCaptureRequestPayload> CODEC = StreamCodec.of(GpuCaptureRequestPayload::write, GpuCaptureRequestPayload::read);
    public GpuCaptureRequestPayload(int id, String type, int w, int h, double fov, double x, double y, double z, float yaw, float pitch, double viewHeight) {
        this(id,type,w,h,fov,x,y,z,yaw,pitch,viewHeight,"{}");
    }
    public com.google.gson.JsonObject options() { return com.google.gson.JsonParser.parseString(optionsJson).getAsJsonObject(); }
    public GpuCaptureRequestPayload {
        if (optionsJson == null || optionsJson.length() > 8192) throw new IllegalArgumentException("Capture options exceed wire limit.");
        com.tico.mineagent.capture.CaptureChannels.validateOptions(com.google.gson.JsonParser.parseString(optionsJson).getAsJsonObject());
        if (!PERSPECTIVE.equals(captureType) && !ORTHOGRAPHIC.equals(captureType))
            throw new IllegalArgumentException("Unknown GPU capture type: " + captureType);
        if (!Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)
                || !Float.isFinite(yawDegrees) || !Float.isFinite(pitchDegrees) || Math.abs(pitchDegrees) > 90)
            throw new IllegalArgumentException("Capture coordinates and angles must be finite, with pitch between -90 and 90.");
        if (ORTHOGRAPHIC.equals(captureType)) com.tico.mineagent.capture.OrthographicView.validateHeight(viewHeight);
        if (com.google.gson.JsonParser.parseString(optionsJson).getAsJsonObject().has("section") && !ORTHOGRAPHIC.equals(captureType)) throw new IllegalArgumentException("Section capture requires an orthographic camera.");
    }
    public GpuCaptureRequestPayload withRequestId(int id) {
        return new GpuCaptureRequestPayload(id, captureType, width, height, fovDegrees,
                cameraX, cameraY, cameraZ, yawDegrees, pitchDegrees, viewHeight, optionsJson);
    }
    @Override public Type<? extends CustomPacketPayload> type() { return ID; }
    private static void write(RegistryFriendlyByteBuf b, GpuCaptureRequestPayload p) {
        b.writeInt(p.requestId); b.writeUtf(p.captureType, 32); b.writeInt(p.width); b.writeInt(p.height);
        b.writeDouble(p.fovDegrees); b.writeDouble(p.cameraX); b.writeDouble(p.cameraY); b.writeDouble(p.cameraZ);
        b.writeFloat(p.yawDegrees); b.writeFloat(p.pitchDegrees); b.writeDouble(p.viewHeight); b.writeUtf(p.optionsJson, 8192);
    }
    private static GpuCaptureRequestPayload read(RegistryFriendlyByteBuf b) {
        return new GpuCaptureRequestPayload(b.readInt(), b.readUtf(32), b.readInt(), b.readInt(),
                b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(), b.readFloat(), b.readFloat(), b.readDouble(), b.readUtf(8192));
    }
}
