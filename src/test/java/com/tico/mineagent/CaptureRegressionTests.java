package com.tico.mineagent;

import com.google.gson.*;
import com.tico.mineagent.capture.*;
import com.tico.mineagent.agent.*;
import com.tico.mineagent.network.GpuCaptureRequestPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import java.util.*;

final class CaptureRegressionTests {
    private static int checks;
    static int run() {
        for(Matrix4f p:List.of(new Matrix4f().perspective(1.2f,1.5f,.05f,1000),new Matrix4f().setOrtho(-20,20,-15,15,-100,100))) {
            for(float distance:new float[]{.1f,1,10,70}) {
                Vector4f projected=new Vector4f(0,0,-distance,1).mul(p);
                float depth=DepthValues.viewDepth(new Matrix4f(p).invert(),(projected.z/projected.w+1)*.5f,0,0);
                check(Math.abs(depth-distance)<distance*.001+.0001,"metric depth reconstruction");
            }
            check(Float.isNaN(DepthValues.viewDepth(new Matrix4f(p).invert(),1,0,0)),"background invalid");
        }
        check(DepthValues.preview(Float.NaN,0,100)==0,"invalid depth transparent");
        check(DepthValues.preview(0,0,100)==0xffffffff,"near white");
        check(DepthValues.preview(100,0,100)==0xff000000,"far black");
        var quad=List.of(vertex(-1,-1,0),vertex(1,-1,0),vertex(1,1,0),vertex(-1,1,0));
        var cut=SectionGeometry.clip(quad,Vec3.ZERO,new Vec3(1,0,0));
        check(cut.polygon().size()==4 && cut.edges().size()==1,"quad cut produces boundary");
        check(cut.polygon().stream().allMatch(v->v.position().x>=0),"retained side");
        var edges=loop(new double[][]{{0,0},{3,0},{3,1},{1,1},{1,3},{0,3}});
        var fill=SectionGeometry.fill(edges,Vec3.ZERO,new Vec3(0,0,1));
        check(!fill.open() && Math.abs(area(fill)-5)<1e-6,"concave cap excludes missing corner");
        edges=new ArrayList<>(loop(new double[][]{{0,0},{4,0},{4,4},{0,4}}));
        edges.addAll(loop(new double[][]{{1,1},{3,1},{3,3},{1,3}}));
        check(Math.abs(area(SectionGeometry.fill(edges,Vec3.ZERO,new Vec3(0,0,1)))-12)<1e-6,"cap preserves hole");
        edges.removeLast();check(SectionGeometry.fill(edges,Vec3.ZERO,new Vec3(0,0,1)).open(),"open cross section reported");
        JsonObject args=JsonParser.parseString("{\"target\":\"1,2,3\",\"yaw_degrees\":30,\"pitch_degrees\":20,\"view_height\":20,\"width\":512,\"height\":512,\"include_depth\":true}").getAsJsonObject();
        CaptureChannels.validateCamera(args,false);checks++;
        JsonObject bad=args.deepCopy();bad.addProperty("depth_far",0);reject(()->CaptureChannels.validateCamera(bad,false));
        JsonObject bad2=args.deepCopy();bad2.addProperty("include_depth","true");reject(()->CaptureChannels.validateCamera(bad2,false));
        JsonObject bad3=args.deepCopy();bad3.addProperty("sandbox",true);reject(()->CaptureChannels.validateCamera(bad3,false));
        reject(()->CaptureChannels.validateRegion(BlockPos.ZERO,new BlockPos(128,1,1)));
        reject(()->CaptureChannels.validateRegion(BlockPos.ZERO,new BlockPos(63,63,63)));
        for(String name:List.of(MineAgentToolRegistry.CLIENT_DEPTH_TOOL,MineAgentToolRegistry.CLIENT_SECTION_TOOL)) {
            var m=AgentToolMetadata.forName(name,true);
            check(m.captureTool() && !m.queryTool() && !m.worldChanging() && !m.sandboxRequired(),"capture cadence and boundary metadata");
        }
        var payload=new GpuCaptureRequestPayload(0,"orthographic",512,512,60,1,2,3,30,20,20,"{\"include_depth\":true}");
        check(payload.withRequestId(42).options().get("include_depth").getAsBoolean(),"request id clone retains channels");
        return checks;
    }
    private static SectionGeometry.Vertex vertex(double x,double y,double z) {return new SectionGeometry.Vertex(new Vec3(x,y,z),0,0,1,1,1,1);}
    private static List<SectionGeometry.Segment> loop(double[][] points) {
        List<SectionGeometry.Segment> out=new ArrayList<>();
        for(int i=0;i<points.length;i++) {double[] a=points[i],b=points[(i+1)%points.length];out.add(new SectionGeometry.Segment(new Vec3(a[0],a[1],0),new Vec3(b[0],b[1],0)));}
        return out;
    }
    private static double area(SectionGeometry.Fill fill) {
        double sum=0;var points=fill.triangles();
        for(int i=0;i<points.size();i+=3) sum+=points.get(i+1).subtract(points.get(i)).cross(points.get(i+2).subtract(points.get(i))).length()/2;
        return sum;
    }
    private static void check(boolean ok,String message) {checks++;if(!ok)throw new AssertionError(message);}
    private static void reject(Runnable action) {checks++;try{action.run();}catch(IllegalArgumentException expected){return;}throw new AssertionError("Invalid capture accepted");}
}
