package com.tico.mineagent.client.capture;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.*;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import java.util.OptionalInt;
import java.util.OptionalDouble;

/** Private targets, vertex buffers and uniforms; never binds or clears the window target. */
final class CapturePasses {
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mineagent",path); }
    static final RenderPipeline SECTION = RenderPipeline.builder().withLocation(id("pipeline/section"))
            .withVertexShader(id("core/section")).withFragmentShader(id("core/section"))
            .withUniform("CaptureTransform",UniformType.UNIFORM_BUFFER).withSampler("Sampler0")
            .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR,VertexFormat.Mode.TRIANGLES)
            .withCull(false).withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST).withDepthWrite(true).withoutBlend().build();
    static final RenderPipeline DEPTH = RenderPipeline.builder().withLocation(id("pipeline/depth_pack"))
            .withVertexShader(id("core/depth_pack")).withFragmentShader(id("core/depth_pack"))
            .withSampler("DepthSampler").withVertexFormat(DefaultVertexFormat.EMPTY,VertexFormat.Mode.TRIANGLES)
            .withCull(false).withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).withoutBlend().build();

    static void section(RenderTarget target, MeshData mesh, Matrix4f transform, GpuTextureView atlas) {
        if (mesh == null) return;
        var device=RenderSystem.getDevice();
        if (!device.precompilePipeline(SECTION).isValid()) throw new IllegalStateException("Section capture shader failed to compile.");
        try (mesh; MemoryStack stack=MemoryStack.stackPush();
             GpuBuffer uniform=device.createBuffer(()->"MineAgent section transform",GpuBuffer.USAGE_UNIFORM,transform.get(stack.malloc(64)));
             GpuBuffer vertices=device.createBuffer(()->"MineAgent section vertices",GpuBuffer.USAGE_VERTEX,mesh.vertexBuffer());
             RenderPass pass=device.createCommandEncoder().createRenderPass(()->"MineAgent section",target.getColorTextureView(),OptionalInt.empty(),target.getDepthTextureView(),OptionalDouble.empty())) {
            pass.setPipeline(SECTION); pass.setUniform("CaptureTransform",uniform);
            pass.bindSampler("Sampler0",atlas); pass.setVertexBuffer(0,vertices);
            pass.draw(0,mesh.drawState().vertexCount());
        }
    }
    static void depth(RenderTarget source,RenderTarget packed) {
        var device=RenderSystem.getDevice();
        if (!device.precompilePipeline(DEPTH).isValid()) throw new IllegalStateException("Depth capture shader failed to compile.");
        try (RenderPass pass=device.createCommandEncoder().createRenderPass(()->"MineAgent depth pack",packed.getColorTextureView(),OptionalInt.empty())) {
            pass.setPipeline(DEPTH); pass.bindSampler("DepthSampler",source.getDepthTextureView()); pass.draw(0,3);
        }
    }
}
