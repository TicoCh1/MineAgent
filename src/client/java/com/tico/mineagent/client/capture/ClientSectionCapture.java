package com.tico.mineagent.client.capture;

import com.google.gson.*;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.*;
import com.tico.mineagent.capture.*;
import com.tico.mineagent.client.util.ClientDeferredTasks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Tessellates a bounded private region, including faces omitted from the player's chunk mesh. */
final class ClientSectionCapture {
    private static final Set<Job> ACTIVE=new HashSet<>();
    static void cancelPending() {
        for(Job job:List.copyOf(ACTIVE)) {job.memory.close();job.future.completeExceptionally(new IllegalStateException("Section capture cancelled on disconnect."));}
        ACTIVE.clear();
    }
    static CompletableFuture<Void> render(Minecraft client,RenderTarget target,ClientGpuCaptureContext.CameraSpec camera,
                                           Matrix4f projection,JsonObject options,JsonObject metadata) {
        var job=new Job(client,target,camera,projection,options,metadata);
        ACTIVE.add(job);job.future.whenComplete((value,error)->ACTIVE.remove(job));
        job.step();
        return job.future;
    }
    private static final class Job {
        final Minecraft client; final net.minecraft.client.multiplayer.ClientLevel level;
        final RenderTarget target; final Matrix4f transform; final JsonObject metadata;
        final Vec3 origin,point,normal; final boolean cap;
        final Iterator<BlockPos> positions;
        final ByteBufferBuilder memory;
        final BufferBuilder buffer;
        final CompletableFuture<Void> future=new CompletableFuture<>();
        int vertices,blocks,fluids,special,open,translucent,inputVertices;
        Job(Minecraft client,RenderTarget target,ClientGpuCaptureContext.CameraSpec camera,Matrix4f projection,JsonObject section,JsonObject metadata) {
            this.client=client;this.level=client.level;this.target=target;this.metadata=metadata;
            BlockPos min=CaptureChannels.blockVector(section,"min"),max=CaptureChannels.blockVector(section,"max");
            CaptureChannels.validateRegion(min,max);
            if (min.getY()<level.getMinY() || max.getY()>=level.getMaxY()) throw new IllegalArgumentException("Section region exceeds world height.");
            origin=new Vec3(min.getX(),min.getY(),min.getZ());
            point=CaptureChannels.readVector(section,"plane_point").subtract(origin);
            normal=CaptureChannels.readVector(section,"plane_normal").normalize().scale(section.get("keep_side").getAsString().equals("positive")?1:-1);
            cap=section.get("cap").getAsBoolean(); positions=BlockPos.betweenClosed(min,max).iterator();
            Vec3 cam=camera.position().subtract(origin);
            Matrix4f view=new Matrix4f().rotationX((float)Math.toRadians(camera.pitch())).rotateY((float)Math.toRadians(camera.yaw()+180))
                    .translate((float)-cam.x,(float)-cam.y,(float)-cam.z);
            transform=new Matrix4f(projection).mul(view);
            memory=new ByteBufferBuilder(1024*1024);
            buffer=new BufferBuilder(memory,VertexFormat.Mode.TRIANGLES,DefaultVertexFormat.POSITION_TEX_COLOR);
            metadata.add("section",section.deepCopy());
            metadata.addProperty("section_lighting","normalized model colors and directional face shading");
            metadata.addProperty("section_alpha_policy","alpha below 0.1 discarded; remaining fragments treated as opaque surfaces");
        }
        void step() {
            if(future.isDone()) return;
            try {
                if (client.level!=level) throw new IllegalStateException("Client world changed during section capture.");
                for (int i=0;i<256 && positions.hasNext();i++) block(positions.next().immutable());
                if (positions.hasNext()) { ClientDeferredTasks.afterClientTicks(1,this::step);return; }
                CapturePasses.section(target,buffer.build(),transform,client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView());
                metadata.addProperty("section_model_blocks",blocks); metadata.addProperty("section_vertices",vertices);
                JsonArray warnings=metadata.getAsJsonArray("warnings");
                if (fluids>0) warnings.add("Section omitted fluid geometry in "+fluids+" blocks; use ordinary capture for fluid appearance.");
                if (special>0) warnings.add("Section omitted special/block-entity rendering in "+special+" blocks; static model portions are included when available.");
                if (open>0) warnings.add("Could not cap "+open+" open model cross-sections; their clipped surfaces remain visible.");
                if (translucent>0) warnings.add("Section renders "+translucent+" translucent block models as opaque geometry; optical transparency is not reproduced.");
                metadata.addProperty("section_entities_included",false);
                metadata.getAsJsonArray("notes").add("Section captures static block models only. Entities are excluded; model caps use even-odd filling and may differ for overlapping model elements or alpha-cutout textures.");
                memory.close(); future.complete(null);
            } catch (Throwable error) { memory.close();future.completeExceptionally(error); }
        }
        void block(BlockPos pos) {
            if (!level.hasChunkAt(pos)) throw new IllegalArgumentException("Section region contains an unloaded client chunk at "+pos.toShortString()+". Move/load the region first.");
            var state=level.getBlockState(pos);
            if (state.isAir()) return;
            if (!state.getFluidState().isEmpty()) fluids++;
            if (state.hasBlockEntity() || state.getRenderShape()!=RenderShape.MODEL) special++;
            if (state.getRenderShape()!=RenderShape.MODEL) return;
            blocks++;
            var dispatcher=client.getBlockRenderer();
            var model=dispatcher.getBlockModel(state);
            PoseStack pose=new PoseStack(); pose.translate(pos.getX()-origin.x,pos.getY()-origin.y,pos.getZ()-origin.z);
            Collector collector=new Collector(this);
            // cull=false is essential: removing a foreground solid must reveal hidden neighbor faces.
            // Fabric public API preserves emitQuads/custom models and works with the active renderer provider.
            boolean[] hasTranslucent={false};
            dispatcher.getModelRenderer().render(level,model,state,pos,pose,layer->{
                if(layer==net.minecraft.client.renderer.chunk.ChunkSectionLayer.TRANSLUCENT) hasTranslucent[0]=true;
                return collector;
            },false,state.getSeed(pos),net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
            if(hasTranslucent[0]) translucent++;
            collector.finish();
            if (cap && !collector.edges.isEmpty()) {
                var fill=SectionGeometry.fill(collector.edges,point,normal);
                if (fill.open()) open++;
                for (Vec3 p:fill.triangles()) vertex(new SectionGeometry.Vertex(p,-1,-1,.95,.56,.22,1));
            }
        }
        void vertex(SectionGeometry.Vertex v) {
            if (++vertices>2_000_000) throw new IllegalArgumentException("Section exceeds the 2,000,000 vertex capture budget; reduce the read region.");
            Vec3 p=v.position();
            buffer.addVertex((float)p.x,(float)p.y,(float)p.z).setUv((float)v.u(),(float)v.v())
                    .setColor((int)(v.r()*255),(int)(v.g()*255),(int)(v.b()*255),(int)(v.a()*255));
        }
    }
    private static final class Collector implements VertexConsumer {
        final Job job; final List<SectionGeometry.Vertex> quad=new ArrayList<>(4);
        final List<SectionGeometry.Segment> edges=new ArrayList<>();
        Vec3 position; float u,v; int r=255,g=255,b=255,a=255;
        Collector(Job job) {this.job=job;}
        public VertexConsumer addVertex(float x,float y,float z) {
            if(++job.inputVertices>4_000_000) throw new IllegalArgumentException("Section exceeds the tessellation budget; reduce the region.");
            flush();position=new Vec3(x,y,z);return this; }
        public VertexConsumer setColor(int r,int g,int b,int a) {this.r=r;this.g=g;this.b=b;this.a=a;return this;}
        public VertexConsumer setUv(float u,float v) {this.u=u;this.v=v;return this;}
        public VertexConsumer setUv1(int u,int v) {return this;}
        public VertexConsumer setUv2(int u,int v) {return this;}
        public VertexConsumer setNormal(float x,float y,float z) {return this;}
        void flush() {
            if (position==null) return;
            quad.add(new SectionGeometry.Vertex(position,u,v,r/255.,g/255.,b/255.,a/255.));position=null;
            if (quad.size()==4) {
                var clipped=SectionGeometry.clip(quad,job.point,job.normal);
                edges.addAll(clipped.edges());
                if(edges.size()>1024) throw new IllegalArgumentException("A sectioned block model exceeds the 1024 cut-edge budget.");
                var p=clipped.polygon();
                for(int i=1;i+1<p.size();i++) {job.vertex(p.getFirst());job.vertex(p.get(i));job.vertex(p.get(i+1));}
                quad.clear();
            }
        }
        void finish() {flush();if(!quad.isEmpty()) throw new IllegalStateException("Block tessellator emitted incomplete quads.");}
    }
}
