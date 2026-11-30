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
        verifyOrthographicCameraCube();
        verifyTerrainReadinessBudget();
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
                verifyCaptureScope(scene);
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
        verifyFrustumMixinTarget();
    }
    private static void verifyFrustumMixinTarget() throws Exception {
        boolean[] target={false}, invoked={false}, guarded={false}, cancels={false}, cull={false}, compile={false};
        java.util.Set<String> captureCalls = new java.util.HashSet<>();
        String descriptor="(Lnet/minecraft/client/renderer/culling/Frustum;)Lnet/minecraft/client/renderer/culling/Frustum;";
        try(var input=CaptureGpuSmokeTest.class.getResourceAsStream("/net/minecraft/client/renderer/LevelRenderer.class")) {
            new org.objectweb.asm.ClassReader(input).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                public org.objectweb.asm.MethodVisitor visitMethod(int access,String name,String desc,String signature,String[] exceptions) {
                    if(name.equals("offsetFrustum") && desc.equals(descriptor))target[0]=(access&org.objectweb.asm.Opcodes.ACC_STATIC)!=0;
                    if(name.equals("cullTerrain") && desc.equals("(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Z)V"))cull[0]=true;
                    if(name.equals("compileSections") && desc.equals("(Lnet/minecraft/client/Camera;)V"))compile[0]=true;
                    if(!name.equals("cullTerrain"))return null;
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        public void visitMethodInsn(int opcode,String owner,String name,String desc,boolean itf) {
                            if(owner.equals("net/minecraft/client/renderer/LevelRenderer") && name.equals("offsetFrustum") && desc.equals(descriptor))invoked[0]=true;
                        }
                    };
                }
            },0);
        }
        try(var input=CaptureGpuSmokeTest.class.getResourceAsStream("/com/tico/mineagent/client/mixin/LevelRendererCaptureMixin.class")) {
            new org.objectweb.asm.ClassReader(input).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                public org.objectweb.asm.MethodVisitor visitMethod(int access,String name,String desc,String signature,String[] exceptions) {
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        public void visitMethodInsn(int opcode,String owner,String name,String descriptor,boolean itf) {
                            captureCalls.add(owner+"."+name);
                            if(owner.equals("com/tico/mineagent/client/capture/ClientGpuCaptureContext") && name.equals("isOrthographic"))guarded[0]=true;
                            if(owner.equals("org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable") && name.equals("setReturnValue"))cancels[0]=true;
                        }
                    };
                }
            },0);
        }
        check(target[0] && invoked[0],"orthographic hook matches the actual static terrain-culling entry point");
        check(guarded[0] && cancels[0],"orthographic hook is scoped and cancels vanilla retreat");
        check(cull[0] && compile[0],"capture terrain hooks match actual Minecraft cull and compile signatures");
        check(captureCalls.contains("com/tico/mineagent/client/capture/ClientGpuCaptureContext.restoreTerrainOnEnd")
                && captureCalls.contains("net/minecraft/client/renderer/chunk/SectionRenderDispatcher.setCameraPosition"),"capture terrain restores scoped lists and dispatcher position");
        check(captureCalls.contains("com/tico/mineagent/client/capture/CaptureTerrainBudget.beforeRebuild")
                && captureCalls.contains("net/minecraft/client/renderer/chunk/SectionRenderDispatcher.rebuildSectionSync")
                && captureCalls.contains("net/minecraft/client/renderer/chunk/SectionRenderDispatcher.uploadAllPendingUploads"),"capture readiness uses bounded synchronous mesh preparation and upload");
        try(var input=CaptureGpuSmokeTest.class.getResourceAsStream("/mineagent.client.mixins.json")) {
            var config=com.google.gson.JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
            check(config.getAsJsonArray("client").asList().stream().anyMatch(value->value.getAsString().equals("LevelRendererCaptureMixin")),"orthographic culling mixin registered in client configuration");
            check(config.getAsJsonArray("client").asList().stream().anyMatch(value->value.getAsString().equals("SectionRenderDispatcherCaptureAccessor")),"dispatcher restoration accessor registered");
        }
    }
    private static void verifyOrthographicCameraCube() {
        // Reproduce the live 960x720, 12-block-high support prototype camera without invoking
        // vanilla's unbounded offsetToFullyIncludeCameraCube loop. Its off-centre 8-block cell
        // remains outside the lateral planes, regardless of retreat along the view direction.
        var target=new net.minecraft.world.phys.Vec3(5.5,-56.5,5.5);
        var camera=com.tico.mineagent.capture.OrthographicView.cameraPosition(target,45,12,12);
        var rotation=new org.joml.Quaternionf().rotationYXZ((float)Math.PI-(float)Math.toRadians(45),-(float)Math.toRadians(12),0).conjugate();
        var projection=new Matrix4f().setOrtho(-8,8,-6,6,-256,256);
        var frustum=new net.minecraft.client.renderer.culling.Frustum(new Matrix4f().rotation(rotation),projection);
        frustum.prepare(camera.x,camera.y,camera.z);
        var cube=new net.minecraft.world.level.levelgen.structure.BoundingBox(
                (int)Math.floor(camera.x/8)*8,(int)Math.floor(camera.y/8)*8,(int)Math.floor(camera.z/8)*8,
                (int)Math.ceil(camera.x/8)*8-1,(int)Math.ceil(camera.y/8)*8-1,(int)Math.ceil(camera.z/8)*8-1);
        check(frustum.cubeInFrustum(cube)!=org.joml.FrustumIntersection.INSIDE,"live camera cube does not fit the narrow orthographic view");
        boolean cannotFit=true;
        for(int step=0;step<4096;step++) {
            frustum.offset(-4);
            cannotFit&=frustum.cubeInFrustum(cube)!=org.joml.FrustumIntersection.INSIDE;
        }
        check(cannotFit,"retreat cannot resolve the orthographic lateral camera-cube exclusion");
        frustum.prepare(camera.x,camera.y,camera.z);
        var copy=new net.minecraft.client.renderer.culling.Frustum(frustum);
        check(copy.getCamX()==camera.x && copy.getCamY()==camera.y && copy.getCamZ()==camera.z,"parallel cull copy preserves camera position");
        check(copy.isVisible(new net.minecraft.world.phys.AABB(5,-60,5,6,-54,6)),"unshifted orthographic cull view retains the visible support");
    }
    private static void verifyCaptureScope(RenderTarget scene) {
        check(!ClientGpuCaptureContext.isOrthographic(),"ordinary player rendering keeps vanilla frustum offset");
        var position=new net.minecraft.world.phys.Vec3(0,0,0);
        try {
            ClientGpuCaptureContext.begin(scene,new ClientGpuCaptureContext.CameraSpec(position,45,12,60,ClientGpuCaptureContext.ProjectionMode.ORTHOGRAPHIC,6,256));
            check(ClientGpuCaptureContext.isOrthographic(),"active parallel capture enables narrow-frustum guard");
            ClientGpuCaptureContext.begin(scene,new ClientGpuCaptureContext.CameraSpec(position,45,12,60));
            check(!ClientGpuCaptureContext.isOrthographic(),"perspective capture keeps vanilla frustum offset");
        } finally {ClientGpuCaptureContext.end();}
        check(!ClientGpuCaptureContext.isOrthographic(),"capture completion restores ordinary frustum policy");
        var restored = new java.util.concurrent.atomic.AtomicInteger();
        ClientGpuCaptureContext.begin(scene,new ClientGpuCaptureContext.CameraSpec(position,0,0,60));
        ClientGpuCaptureContext.restoreTerrainOnEnd(restored::incrementAndGet);
        ClientGpuCaptureContext.end(); ClientGpuCaptureContext.end();
        check(restored.get()==1,"capture terrain restoration runs exactly once");
        ClientGpuCaptureContext.begin(scene,new ClientGpuCaptureContext.CameraSpec(position,0,0,60));
        ClientGpuCaptureContext.restoreTerrainOnEnd(()->{restored.incrementAndGet();throw new IllegalStateException("scope cleanup probe");});
        try {ClientGpuCaptureContext.end();throw new AssertionError("cleanup probe did not fail");}
        catch(IllegalStateException expected) {check(!ClientGpuCaptureContext.active(),"capture failure still clears global capture scope");}
        ClientGpuCaptureContext.end();
        check(restored.get()==2,"failed cleanup cannot leak or repeat terrain restoration");
    }
    private static void verifyTerrainReadinessBudget() {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var budget = new CaptureTerrainBudget(clock::get);
        for(int section=0;section<CaptureTerrainBudget.MAX_REBUILDS;section++)budget.beforeRebuild();
        check(budget.rebuilt()==CaptureTerrainBudget.MAX_REBUILDS,"readiness permits its exact bounded section count");
        try {budget.beforeRebuild();throw new AssertionError("unbounded capture mesh rebuild");}
        catch(IllegalStateException expected) {check(expected.getMessage().contains("Capture terrain is incomplete"),"section budget exhaustion fails capture explicitly");}
        check(budget.rebuilt()==CaptureTerrainBudget.MAX_REBUILDS,"rejected rebuild does not consume work beyond the limit");
        var timed = new CaptureTerrainBudget(clock::get);
        timed.beforeRebuild();
        clock.set(CaptureTerrainBudget.READINESS_MILLIS*1_000_000L);
        try {timed.checkTime();throw new AssertionError("late terrain incorrectly marked ready");}
        catch(IllegalStateException expected) {check(expected.getMessage().contains("incomplete"),"slow indivisible section work returns an incomplete result");}
        try {timed.beforeRebuild();throw new AssertionError("rebuild scheduled after deadline");}
        catch(IllegalStateException expected) {check(timed.rebuilt()==1,"expired readiness cannot start another rebuild");}
    }
    private static CompletableFuture<NativeImage> color(RenderTarget target) {var future=new CompletableFuture<NativeImage>();Screenshot.takeScreenshot(target,future::complete);return future;}
    private static <T> T await(CompletableFuture<T> future) throws Exception {
        GL11.glFinish();long end=System.nanoTime()+10_000_000_000L;
        while(!future.isDone() && System.nanoTime()<end) {RenderSystem.executePendingTasks();Thread.sleep(1);}
        return future.get(1,java.util.concurrent.TimeUnit.SECONDS);
    }
    private static void check(boolean condition,String label) {checks++;if(!condition)throw new AssertionError(label);}
}
