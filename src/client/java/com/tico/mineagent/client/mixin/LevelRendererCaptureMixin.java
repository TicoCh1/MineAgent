package com.tico.mineagent.client.mixin;

import com.tico.mineagent.client.capture.ClientGpuCaptureContext;
import com.tico.mineagent.client.capture.CaptureTerrainBudget;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererCaptureMixin {
    @Shadow @Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
    @Shadow @Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> nearbyVisibleSections;
    @Shadow private ViewArea viewArea;
    @Shadow private ClientLevel level;
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;

    @Inject(method = "cullTerrain", at = @At("HEAD"), cancellable = true)
    private void mineagent$collectCaptureTerrain(Camera camera, Frustum frustum, boolean spectator, CallbackInfo ci) {
        if (!ClientGpuCaptureContext.active()) return;
        if (viewArea == null || level == null || sectionRenderDispatcher == null)
            throw CaptureTerrainBudget.incomplete("the client render area is unavailable");
        var oldVisible = new ObjectArrayList<>(visibleSections);
        var oldNearby = new ObjectArrayList<>(nearbyVisibleSections);
        var dispatcher = sectionRenderDispatcher;
        var oldPosition = ((SectionRenderDispatcherCaptureAccessor) dispatcher).mineagent$getCameraPosition();
        ClientGpuCaptureContext.restoreTerrainOnEnd(() -> {
            visibleSections.clear(); visibleSections.addAll(oldVisible);
            nearbyVisibleSections.clear(); nearbyVisibleSections.addAll(oldNearby);
            dispatcher.setCameraPosition(oldPosition);
        });
        visibleSections.clear(); nearbyVisibleSections.clear();
        dispatcher.setCameraPosition(camera.getPosition());
        // A virtual camera must not relocate the player's toroidal render area or read the
        // asynchronously rebuilt player occlusion graph during its first offscreen frame.
        // Reuse loaded render sections and test their actual bounds against this exact view.
        for (var section : viewArea.sections) {
            if (!frustum.isVisible(section.getBoundingBox())) continue;
            long node = section.getSectionNode();
            int x = SectionPos.x(node), y = SectionPos.y(node), z = SectionPos.z(node);
            if (!level.getChunkSource().hasChunk(x, z)) continue;
            var chunk = level.getChunk(x, z);
            if (chunk.getSection(level.getSectionIndexFromSectionY(y)).hasOnlyAir()) continue;
            if (visibleSections.size() >= 4096) throw CaptureTerrainBudget.incomplete("more than 4096 nonempty terrain sections intersect the view");
            visibleSections.add(section);
            // Vanilla uses this list for synchronous prioritisation/resorting. Capture readiness
            // handles every selected section itself, independently of the player's update setting.
            nearbyVisibleSections.add(section);
        }
        if (visibleSections.isEmpty()) throw CaptureTerrainBudget.incomplete("no loaded nonempty terrain intersects the requested view");
        ci.cancel();
    }

    @Inject(method = "compileSections", at = @At("HEAD"), cancellable = true)
    private void mineagent$readyCaptureTerrain(Camera camera, CallbackInfo ci) {
        if (!ClientGpuCaptureContext.active()) return;
        var budget = new CaptureTerrainBudget();
        var regions = new RenderRegionCache();
        for (var section : visibleSections) {
            if (!section.isDirty() && section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED) continue;
            budget.beforeRebuild();
            if (!section.hasAllNeighbors()) throw CaptureTerrainBudget.incomplete("a visible section is missing loaded neighbor chunks");
            var previous = section.getSectionMesh();
            sectionRenderDispatcher.rebuildSectionSync(section, regions);
            // compileSync produces an upload future; draining vanilla's main-thread uploads is
            // required before checking readiness. Never wait on that future on the render thread.
            sectionRenderDispatcher.uploadAllPendingUploads();
            if (section.getSectionMesh() == previous || section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED)
                throw CaptureTerrainBudget.incomplete("a visible section mesh did not finish its synchronous upload");
            section.setNotDirty();
            budget.checkTime();
        }
        budget.checkTime();
        ClientGpuCaptureContext.terrainReady(visibleSections.size(), budget.rebuilt());
        ci.cancel();
    }

    @Inject(method = "offsetFrustum", at = @At("HEAD"), cancellable = true)
    private static void mineagent$keepOrthographicCullFrustum(Frustum frustum, CallbackInfoReturnable<Frustum> cir) {
        if (ClientGpuCaptureContext.isOrthographic()) {
            // Vanilla retreats a perspective frustum until its camera's 8-block cube is fully inside.
            // Retreat cannot widen an orthographic frustum. Narrow views or an off-centre camera
            // cube make that unbounded loop impossible to satisfy, freezing the render thread.
            // Keep the exact parallel view's culling planes; ordinary/perspective rendering is vanilla.
            cir.setReturnValue(new Frustum(frustum));
        }
    }
}
