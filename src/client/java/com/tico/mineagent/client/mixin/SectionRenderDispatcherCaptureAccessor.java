package com.tico.mineagent.client.mixin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionRenderDispatcher.class)
public interface SectionRenderDispatcherCaptureAccessor {
    @Accessor("cameraPosition")
    Vec3 mineagent$getCameraPosition();
}
