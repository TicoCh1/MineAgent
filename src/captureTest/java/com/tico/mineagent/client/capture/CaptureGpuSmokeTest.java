package com.tico.mineagent.client.capture;

import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Screenshot;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

/** Real GPU test with an invisible window and no Minecraft world/player. Not part of CI check. */
public final class CaptureGpuSmokeTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        verifyMixinTargets();
        if(!GLFW.glfwInit()) throw new IllegalStateException("GLFW initialization failed");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,3);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(32,32,"MineAgent capture test (hidden)",0,0);
        if(window==0) throw new IllegalStateException("Could not create hidden OpenGL context");
        try {
            GLFW.glfwMakeContextCurrent(window);RenderSystem.initRenderThread();
            RenderSystem.initRenderer(window,1,true,(id,type)->{
                String path="/assets/"+id.getNamespace()+"/shaders/"+id.getPath()+(type==com.mojang.blaze3d.shaders.ShaderType.VERTEX?".vsh":".fsh");
                try(var input=CaptureGpuSmokeTest.class.getResourceAsStream(path)) {return input==null?null:new String(input.readAllBytes(),StandardCharsets.UTF_8);}
                catch(Exception error) {throw new RuntimeException(error);}
            },false);
            RenderTarget sentinel=new TextureTarget("Untouched player target sentinel",32,32,true);
            RenderTarget scene=new TextureTarget("Private test scene",32,32,true);
            RenderTarget atlas=new TextureTarget("Test atlas",1,1,false);
            try {
                var encoder=RenderSystem.getDevice().createCommandEncoder();
                encoder.clearColorAndDepthTextures(sentinel.getColorTexture(),0xff2468ac,sentinel.getDepthTexture(),.25);
                encoder.clearColorTexture(atlas.getColorTexture(),0xffffffff);
                for(boolean perspective:new boolean[]{false,true}) {
                    encoder.clearColorAndDepthTextures(scene.getColorTexture(),0xff000000,scene.getDepthTexture(),1);
                    Matrix4f projection=perspective?new Matrix4f().perspective(1.2f,1,.1f,100):new Matrix4f().setOrtho(-2,2,-2,2,-10,10);
                    try(ByteBufferBuilder memory=new ByteBufferBuilder(4096)) {
                        BufferBuilder vertices=new BufferBuilder(memory,VertexFormat.Mode.TRIANGLES,DefaultVertexFormat.POSITION_TEX_COLOR);
                        for(float[] p:new float[][]{{-1,-1,-2},{1,-1,-2},{1,1,-2},{-1,-1,-2},{1,1,-2},{-1,1,-2}})
                            vertices.addVertex(p[0],p[1],p[2]).setUv(-1,-1).setColor(255,64,32,255);
                        CapturePasses.section(scene,vertices.buildOrThrow(),projection,atlas.getColorTextureView());
                    }
                    var data=await(ClientDepthCapture.read(scene,projection));
                    check(Math.abs(data.values()[16*32+16]-2)<.0001,"GPU metric depth at known surface");
                    check(Float.isNaN(data.values()[0]),"GPU background invalid");
                    try(NativeImage image=await(color(scene))) {check((image.getPixel(16,16)&0xffffff)==0xff4020,"private section shader color");}
                }
                var unchanged=await(ClientDepthCapture.read(sentinel,new Matrix4f().setOrtho(-1,1,-1,1,0,4)));
                check(Math.abs(unchanged.values()[0]-1)<.0001,"other target depth preserved");
                try(NativeImage image=await(color(sentinel))) {check((image.getPixel(0,0)&0xffffff)==0x2468ac,"other target color preserved");}
                check(GL11.glGetError()==GL11.GL_NO_ERROR,"no OpenGL errors");
                System.out.println("MineAgent GPU capture checks passed: "+checks+" ("+RenderSystem.getDevice().getRenderer()+")");
            } finally {atlas.destroyBuffers();scene.destroyBuffers();sentinel.destroyBuffers();}
        } finally {net.minecraft.Util.shutdownExecutors();if(RenderSystem.tryGetDevice()!=null)RenderSystem.getDevice().close();GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }
    private static void verifyMixinTargets() throws Exception {
        java.util.Set<String> calls=new java.util.HashSet<>();
        try(var input=CaptureGpuSmokeTest.class.getResourceAsStream("/net/minecraft/client/renderer/GameRenderer.class")) {
            new org.objectweb.asm.ClassReader(input).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                public org.objectweb.asm.MethodVisitor visitMethod(int access,String name,String desc,String signature,String[] exceptions) {
                    if(!name.equals("renderLevel"))return null;
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        public void visitMethodInsn(int opcode,String owner,String name,String descriptor,boolean itf) {calls.add("L"+owner+";"+name+descriptor);}
                    };
                }
            },0);
        }
        java.util.Set<String> targets=new java.util.HashSet<>();
        class AtVisitor extends org.objectweb.asm.AnnotationVisitor {
            AtVisitor(){super(org.objectweb.asm.Opcodes.ASM9);}
            public void visit(String name,Object value){if("target".equals(name) && value instanceof String s)targets.add(s);}
            public org.objectweb.asm.AnnotationVisitor visitArray(String name){return this;}
            public org.objectweb.asm.AnnotationVisitor visitAnnotation(String name,String desc){return this;}
        }
        try(var input=CaptureGpuSmokeTest.class.getResourceAsStream("/com/tico/mineagent/client/mixin/GameRendererCaptureMixin.class")) {
            new org.objectweb.asm.ClassReader(input).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                public org.objectweb.asm.MethodVisitor visitMethod(int access,String name,String desc,String signature,String[] exceptions) {
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        public org.objectweb.asm.AnnotationVisitor visitAnnotation(String desc,boolean visible){return new AtVisitor();}
                    };
                }
            },org.objectweb.asm.ClassReader.SKIP_CODE);
        }
        check(targets.size()==2,"both depth capture injection targets present");
        for(String target:targets)check(calls.contains(target),"capture hook matches actual Minecraft 1.21.10 bytecode: "+target);
    }
    private static CompletableFuture<NativeImage> color(RenderTarget target) {var future=new CompletableFuture<NativeImage>();Screenshot.takeScreenshot(target,future::complete);return future;}
    private static <T> T await(CompletableFuture<T> future) throws Exception {
        GL11.glFinish();long end=System.nanoTime()+10_000_000_000L;
        while(!future.isDone() && System.nanoTime()<end) {RenderSystem.executePendingTasks();Thread.sleep(1);}
        return future.get(1,java.util.concurrent.TimeUnit.SECONDS);
    }
    private static void check(boolean condition,String label) {checks++;if(!condition)throw new AssertionError(label);}
}
