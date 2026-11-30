package com.tico.mineagent.client.capture;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import com.tico.mineagent.MineAgent;
import com.tico.mineagent.client.util.ClientDeferredTasks;
import com.tico.mineagent.network.GpuCaptureRequestPayload;

public final class ClientGpuCapture {
	public static final String TYPE_VIRTUAL_CAMERA = "virtual_camera";
	public static final String TYPE_ORTHOGRAPHIC = "orthographic";
	private static final AtomicInteger NEXT_TEXTURE_ID = new AtomicInteger();
	private static final int MIN_WIDTH = 256;
	private static final int MIN_HEIGHT = 256;
	private static final int MAX_WIDTH = 1920;
	private static final int MAX_HEIGHT = 1080;
	private static final int CAPTURE_SETTLE_TICKS = 2;

	private ClientGpuCapture() {
	}

    public static void cancelPendingSections() {ClientSectionCapture.cancelPending();}

	public static CompletableFuture<GpuCaptureImageSet> capture(GpuCaptureRequestPayload payload) {
		CompletableFuture<GpuCaptureImageSet> future = new CompletableFuture<>();
		Minecraft client = Minecraft.getInstance();
		client.execute(() -> ClientDeferredTasks.afterClientTicks(CAPTURE_SETTLE_TICKS, () -> {
            try {captureOnClient(client,payload,future);} catch(Throwable error) {future.completeExceptionally(error);}
        }));
		return future;
	}

	public static int clampWidth(int width) {
		return Mth.clamp(width <= 0 ? 512 : width, MIN_WIDTH, MAX_WIDTH);
	}

	public static int clampHeight(int height) {
		return Mth.clamp(height <= 0 ? 512 : height, MIN_HEIGHT, MAX_HEIGHT);
	}

	public static double clampFov(double fovDegrees) {
		return Mth.clamp(!Double.isFinite(fovDegrees) || fovDegrees <= 0.0D ? 60.0D : fovDegrees, 30.0D, 90.0D);
	}

	private static void captureOnClient(Minecraft client, GpuCaptureRequestPayload payload, CompletableFuture<GpuCaptureImageSet> future) {
		if (client.level == null || client.player == null) {
			future.completeExceptionally(new IllegalStateException("Cannot capture a GPU screenshot without a loaded client world."));
			return;
		}

		int width = clampWidth(payload.width());
		int height = clampHeight(payload.height());
		float fov = (float) clampFov(payload.fovDegrees());
		long started = System.nanoTime();
        boolean orthographic = TYPE_ORTHOGRAPHIC.equals(payload.captureType());
        Vec3 targetOrPosition = new Vec3(payload.cameraX(), payload.cameraY(), payload.cameraZ());
        ClientGpuCaptureContext.CameraSpec spec = orthographic
                ? new ClientGpuCaptureContext.CameraSpec(
                    com.tico.mineagent.capture.OrthographicView.cameraPosition(targetOrPosition, payload.yawDegrees(), payload.pitchDegrees(), payload.viewHeight()),
                    payload.yawDegrees(), payload.pitchDegrees(), fov, ClientGpuCaptureContext.ProjectionMode.ORTHOGRAPHIC,
                    (float) (payload.viewHeight() / 2), (float) (payload.viewHeight() * 4 + 128))
                : new ClientGpuCaptureContext.CameraSpec(targetOrPosition, payload.yawDegrees(), payload.pitchDegrees(), fov);
        renderOne(client, payload, width, height, spec)
                .whenComplete((bundle, throwable) -> {
                    if (throwable != null) future.completeExceptionally(throwable);
                    else future.complete(new GpuCaptureImageSet(payload.options().has("section")?"section":payload.captureType(),width,height,fov,
                            Math.max(1,(System.nanoTime()-started)/1_000_000),bundle.images(),bundle.metadataJson()));
                });
    }

    private record Bundle(List<GpuCaptureImageSet.Image> images,String metadataJson) {}
    private static CompletableFuture<Bundle> renderOne(Minecraft client,GpuCaptureRequestPayload payload,int width,int height,ClientGpuCaptureContext.CameraSpec spec) {
        var capturedLevel=client.level;
        var options=payload.options();
        boolean depth=options.has("include_depth") && options.get("include_depth").getAsBoolean();
        boolean section=options.has("section");
        String type=section?"section":payload.captureType();
        var metadata=new com.google.gson.JsonObject();
        metadata.add("warnings",new com.google.gson.JsonArray());metadata.add("notes",new com.google.gson.JsonArray());
        metadata.addProperty("capture_type",type);metadata.addProperty("width",width);metadata.addProperty("height",height);
        metadata.addProperty("projection",spec.projection().name().toLowerCase(Locale.ROOT));
        metadata.add("camera_position",com.tico.mineagent.capture.CaptureChannels.vectorJson(spec.position()));
        metadata.addProperty("yaw_degrees",spec.yaw());metadata.addProperty("pitch_degrees",spec.pitch());
        metadata.addProperty("depth_near",com.tico.mineagent.capture.CaptureChannels.number(options,"depth_near",0));
        metadata.addProperty("depth_far",com.tico.mineagent.capture.CaptureChannels.number(options,"depth_far",256));
        CompletableFuture<ClientDepthCapture.Data> depthData=new CompletableFuture<>();
        if(!depth) depthData.complete(null);
        RenderTarget target=new TextureTarget("MineAgent "+type,width,height,true);
        CompletableFuture<Void> rendered;
        try {
            RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(target.getColorTexture(),0x00000000,target.getDepthTexture(),1);
            if(section) {
                float half=spec.orthographicHalfHeight(),clip=Math.max(client.gameRenderer.getDepthFar(),spec.clipDepth());
                var projection=new org.joml.Matrix4f().setOrtho(-half*width/height,half*width/height,-half,half,-clip,clip);
                rendered=ClientSectionCapture.render(client,target,spec,projection,options.getAsJsonObject("section"),metadata)
                        .thenRun(()->{if(depth) ClientDepthCapture.read(target,projection).whenComplete((data,error)->{if(error!=null)depthData.completeExceptionally(error);else depthData.complete(data);});});
            } else {
                HitResult oldHitResult=client.hitResult;
                Entity oldCrosshairPickEntity=client.crosshairPickEntity;
                MobEffectInstance oldNightVision=client.player.getEffect(MobEffects.NIGHT_VISION);
                MobEffectInstance oldNightVisionCopy=oldNightVision==null?null:new MobEffectInstance(oldNightVision);
                var mainCamera = client.gameRenderer.getMainCamera();
                var oldCameraPosition = mainCamera.getPosition();
                float oldCameraYaw = mainCamera.getYRot(), oldCameraPitch = mainCamera.getXRot();
                client.hitResult=null;client.crosshairPickEntity=null;
                java.util.concurrent.atomic.AtomicBoolean depthScheduled=new java.util.concurrent.atomic.AtomicBoolean();
                try {
                    applyCaptureNightVision(client);
                    ClientGpuCaptureContext.begin(target,spec);
                    if(depth) ClientGpuCaptureContext.depthHook(projection -> {depthScheduled.set(true);ClientDepthCapture.read(target,projection)
                            .whenComplete((data,error)->{if(error!=null)depthData.completeExceptionally(error);else depthData.complete(data);});});
                    client.gameRenderer.renderLevel(client.getDeltaTracker());
                    metadata.add("terrain", ClientGpuCaptureContext.terrainMetadata());
                    metadata.getAsJsonArray("notes").add("Terrain is collected from the player's currently loaded render area using the requested camera frustum; dirty visible meshes are readied within bounded work before capture.");
                    if(depth && !depthScheduled.get()) throw new IllegalStateException("Renderer did not expose the scene depth capture hook.");
                } finally {
                    try { ClientGpuCaptureContext.end(); }
                    finally {
                        var accessor = (com.tico.mineagent.client.mixin.CameraAccessor) mainCamera;
                        accessor.mineagent$setPosition(oldCameraPosition);
                        accessor.mineagent$setRotation(oldCameraYaw, oldCameraPitch);
                        client.hitResult=oldHitResult;client.crosshairPickEntity=oldCrosshairPickEntity;
                        restoreNightVision(client,oldNightVisionCopy);
                    }
                }
                rendered=CompletableFuture.completedFuture(null);
            }
        } catch(Throwable error) { target.destroyBuffers();return CompletableFuture.failedFuture(error); }
        CompletableFuture<NativeImage> color=new CompletableFuture<>();
        rendered.whenComplete((unused,error)->{
            if(error!=null) {color.completeExceptionally(error);depthData.completeExceptionally(error);}
            else try {Screenshot.takeScreenshot(target,color::complete);} catch(Throwable failure) {color.completeExceptionally(failure);depthData.completeExceptionally(failure);}
        });
        // Both GPU readbacks finish before disk encoding. Keep render work on the client thread.
        var result=color.thenCombine(depthData,(image,data)->new Object[]{image,data})
                .thenCompose(pair->CompletableFuture.supplyAsync(()->{
                    NativeImage rgb=(NativeImage)pair[0];ClientDepthCapture.Data data=(ClientDepthCapture.Data)pair[1];
                    NativeImage preview=null;
                    try {
                        String rgbPath=ClientCaptureLog.save(type,"camera",rgb);
                        if(rgbPath.isBlank()) throw new IllegalStateException("Failed to save color capture PNG.");
                        metadata.addProperty("color_png",rgbPath);
                        String depthPath="";
                        if(data!=null) {
                            preview=ClientDepthCapture.preview(data,options);
                            depthPath=ClientCaptureLog.save(type,"depth",preview);
                            if(depthPath.isBlank()) throw new IllegalStateException("Failed to save depth preview PNG.");
                            metadata.addProperty("depth_png",depthPath);
                            ClientDepthCapture.saveMetric(data,depthPath,metadata);
                        } else if(section) ClientCaptureLog.appendArtifact(metadata);
                        return new Saved(rgb,preview,rgbPath,depthPath);
                    } catch(Exception error) {rgb.close();if(preview!=null)preview.close();throw new java.util.concurrent.CompletionException(error);}
                },net.minecraft.Util.ioPool()))
                .thenCompose(saved->{
                    CompletableFuture<Bundle> registered=new CompletableFuture<>();
                    client.execute(()->{
                        java.util.ArrayList<GpuCaptureImageSet.Image> images=new java.util.ArrayList<>();
                        try {
                            if(client.level!=capturedLevel) {saved.rgb.close();if(saved.depth!=null)saved.depth.close();throw new IllegalStateException("World changed before capture completion.");}
                            images.add(new GpuCaptureImageSet.Image("camera",register(client,type+"/camera_"+NEXT_TEXTURE_ID.incrementAndGet(),saved.rgb),width,height,saved.rgbPath));
                            if(saved.depth!=null) images.add(new GpuCaptureImageSet.Image("depth",register(client,type+"/depth_"+NEXT_TEXTURE_ID.incrementAndGet(),saved.depth),width,height,saved.depthPath));
                            registered.complete(new Bundle(List.copyOf(images),metadata.toString()));
                        } catch(Throwable error) {for(var image:images)client.getTextureManager().release(image.texture());registered.completeExceptionally(error);}
                    });return registered;
                });
        CompletableFuture.allOf(color,depthData).whenComplete((unused,error)->client.execute(()->{
            target.destroyBuffers();
            if(error!=null && color.isDone() && !color.isCompletedExceptionally()) color.join().close();
        }));
        return result;
    }
    private record Saved(NativeImage rgb,NativeImage depth,String rgbPath,String depthPath) {}

	private static void applyCaptureNightVision(Minecraft client) {
		if (client.player == null) {
			return;
		}
		client.player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 600, 0, true, false, false));
	}

	private static void restoreNightVision(Minecraft client, MobEffectInstance previousNightVision) {
		if (client.player == null) {
			return;
		}
		client.player.removeEffect(MobEffects.NIGHT_VISION);
		if (previousNightVision != null) {
			client.player.addEffect(previousNightVision);
		}
	}

	private static ResourceLocation register(Minecraft client, String path, NativeImage image) {
		String normalizedPath = path.toLowerCase(Locale.ROOT).replace("+", "p").replace("-", "n");
		ResourceLocation location = ResourceLocation.fromNamespaceAndPath(MineAgent.MOD_ID, "gpu_capture/" + normalizedPath);
		DynamicTexture texture = new DynamicTexture(() -> MineAgent.MOD_ID + "/gpu_capture/" + normalizedPath, image);
		client.getTextureManager().register(location, texture);
		return location;
	}

}
