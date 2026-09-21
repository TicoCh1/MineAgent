package com.tico.mineagent.client.capture;

import com.google.gson.*;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.tico.mineagent.capture.*;
import org.joml.Matrix4f;
import java.nio.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

final class ClientDepthCapture {
    record Data(int width,int height,float[] values,Matrix4f projection) {}
    static CompletableFuture<Data> read(RenderTarget source,Matrix4f projection) {
        CompletableFuture<Data> future=new CompletableFuture<>();
        RenderTarget packed=new TextureTarget("MineAgent packed depth",source.width,source.height,false);
        GpuBuffer buffer=null;
        try {
            CapturePasses.depth(source,packed);
            var encoder=RenderSystem.getDevice().createCommandEncoder();
            buffer=RenderSystem.getDevice().createBuffer(()->"MineAgent depth readback",GpuBuffer.USAGE_MAP_READ|GpuBuffer.USAGE_COPY_DST,source.width*source.height*4);
            GpuBuffer completed=buffer; int w=source.width,h=source.height;
            // Native Screenshot forces alpha=255, corrupting float byte 4. Read all four bytes ourselves.
            encoder.copyTextureToBuffer(packed.getColorTexture(),buffer,0,()->{
                try (completed; var mapped=encoder.mapBuffer(completed,true,false)) {
                    ByteBuffer bytes=mapped.data(); float[] values=new float[w*h];
                    for(int y=0;y<h;y++) for(int x=0;x<w;x++) {
                        int i=(y*w+x)*4;
                        int bits=(bytes.get(i)&255)|((bytes.get(i+1)&255)<<8)|((bytes.get(i+2)&255)<<16)|((bytes.get(i+3)&255)<<24);
                        values[(h-1-y)*w+x]=Float.intBitsToFloat(bits);
                    }
                    // Mapping/copying stays on the render thread; metric conversion is CPU-only.
                    CompletableFuture.supplyAsync(()->{
                        Matrix4f inverse=new Matrix4f(projection).invert();
                        for(int y=0;y<h;y++) for(int x=0;x<w;x++)
                            values[y*w+x]=DepthValues.viewDepth(inverse,values[y*w+x],2*(x+.5f)/w-1,1-2*(y+.5f)/h);
                        return new Data(w,h,values,new Matrix4f(projection));
                    },net.minecraft.Util.ioPool()).whenComplete((data,error)->{if(error!=null)future.completeExceptionally(error);else future.complete(data);});
                } catch(Throwable error) {future.completeExceptionally(error);}
                finally {packed.destroyBuffers();}
            },0);
        } catch(Throwable error) {
            if(buffer!=null) buffer.close();packed.destroyBuffers();future.completeExceptionally(error);
        }
        return future;
    }
    static NativeImage preview(Data data,JsonObject options) {
        NativeImage image=new NativeImage(data.width,data.height,false);
        double near=CaptureChannels.number(options,"depth_near",0),far=CaptureChannels.number(options,"depth_far",256);
        for(int y=0;y<data.height;y++) for(int x=0;x<data.width;x++) image.setPixel(x,y,DepthValues.preview(data.values[y*data.width+x],near,far));
        return image;
    }
    static void saveMetric(Data data,String png,JsonObject metadata) throws java.io.IOException {
        Path pfm=Path.of(png+".pfm"),json=Path.of(png+".json");
        metadata.addProperty("depth_pfm",pfm.toString());metadata.addProperty("depth_metadata",json.toString());
        metadata.addProperty("depth_units","blocks along the camera forward axis; not Euclidean ray distance");
        metadata.addProperty("depth_invalid","NaN for background (window depth >= 1) or non-invertible samples");
        metadata.addProperty("depth_source","GPU scene depth attachment before the hand-depth clear; transparent surfaces follow renderer depth-write policy");
        metadata.addProperty("depth_pfm_layout","Pf single channel, little-endian float32, bottom row first");
        JsonArray matrix=new JsonArray(); for(float v:data.projection.get(new float[16])) matrix.add(v);
        metadata.add("projection_matrix_column_major",matrix);
        try(var output=Files.newOutputStream(pfm)) {
            output.write(("Pf\n"+data.width+" "+data.height+"\n-1.0\n").getBytes(StandardCharsets.US_ASCII));
            ByteBuffer row=ByteBuffer.allocate(data.width*4).order(ByteOrder.LITTLE_ENDIAN);
            for(int y=data.height-1;y>=0;y--) {row.clear();for(int x=0;x<data.width;x++) row.putFloat(data.values[y*data.width+x]);output.write(row.array());}
        }
        Files.writeString(json,new GsonBuilder().setPrettyPrinting().create().toJson(metadata),StandardCharsets.UTF_8);
        ClientCaptureLog.appendArtifact(metadata);
    }
}
