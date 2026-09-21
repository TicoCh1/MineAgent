package com.tico.mineagent;

import com.google.gson.*;
import com.tico.mineagent.agent.*;
import com.tico.mineagent.agent.python.*;
import java.util.*;

/** Exercises the actual isolated CPython process and Java plan boundary, without a live world. */
public final class PythonRegressionTests {
    private static int checks;
    public static int run() throws Exception {
        var registries=net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
        var registry=MineAgentToolRegistry.create(net.minecraft.commands.CommandBuildContext.simple(registries,net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS)).tools();Map<String,AgentTool> tools=new HashMap<>();registry.forEach(t->tools.put(t.name(),t));
        check(!tools.containsKey("mineagent_gen")&&tools.containsKey(PythonTools.EXECUTE)&&tools.containsKey(PythonTools.SNAPSHOT),"Python replaces gen and exposes snapshot");
        check(tools.get(PythonTools.SNAPSHOT).metadata().queryTool(),"snapshot classified as query");
        JsonObject request=request("""
            import math
            from math import sin as sine
            include('helpers')
            assert twice(3)==6 and sine(0)==0
            assert 'octaves' in api_help('getFBMNoise') and 'getMetaballNoise' in api_help()
            assert ~1 == -2
            assert unpackRGB(rgb(255,0,4)) == (255,0,4)
            assert unpackRGB(rgb(0.6,0,0)) == (1,0,0)
            assert hslToRGB(*rgbToHSL(255,0,0)) == (255,0,0)
            assert hsvToRGB(*rgbToHSV(0,255,0)) == (0,255,0)
            assert lerp3(0,0,0,2,4,6,.5)==(1,2,3)
            assert distance(0,0,0,3,4,0)==5
            assert map(5,0,10,0,100)==50
            assert abs(rotateY(1,0,0,0,0,0,90)[2]-1)<1e-9
            assert getBlock(0,0,0)==blocks.stone
            assert getLightLevel(0,0,0)==12 and getHighestBlockYAt(0,0)==1
            assert isSolid(blocks.stone) and not isSolid(blocks.air)
            assert isSelected(0,0,0) and not isSelected(9,0,0)
            assert isBlockTagged(blocks.stone,'test:rock')
            assert getBlockRGB(blocks.stone)==8421504
            assert findClosestBlockToRGB(rgb(128,128,128))==blocks.stone
            slab=withBlockProperties(blocks.stone_slab,{'type':'top'})
            assert getBlockProperty(slab,'type')=='top'
            assert 'top' in listBlockProperties(slab)['type']
            assert len(getNeighbors(0,0,0,True))==10
            assert len(getConnectedBlocks(0,0,0))==1
            for fn in (getPerlinNoise,getSimplexNoise,getWhiteNoise,getFBMNoise,getTurbulenceNoise,getRidgeNoise,getDomainWarpNoise,getWorleyNoise,getVoronoiEdgeNoise,getVoronoiEdgeJitter,getGaborNoise,getWaveletNoise,getBlueNoise,getLatticeConvolutionNoise,getPhasorNoise,getPinkNoise,getMetaballNoise,getSplatterNoise):
                n=fn(.123,.456,.789,17)
                assert math.isfinite(n) and n==fn(.123,.456,.789,17)
            assert len(getCurlNoise(.123,.456,.789,17))==3
            assert getPerlinNoise(0,0,0,17)==.5 and getSimplexNoise(0,0,0,17)==.5
            assert getSimplexNoise(.123,.456,.789,17)!=getSimplexNoise(.123,.456,.789,18)
            for x in range(3):
                mc.set_block((x,0,0),blocks.stone)
            mc.set_block('@origin',slab)
            assert getBlockProperty(getBlockState(0,0,0),'type')=='top'
            mc.box((0,0,0),(2,2,2),block=blocks.stone)
            mc.sphere((0,0,0),2,refine=True)
            mc.surface((0,0,0),'bilinear',[[0,0,0],[1,0,0],[0,0,1],[1,0,1]],rows=2,columns=2)
            mc.mesh((0,0,0),vertices=[[0,0,0],[1,0,0],[0,1,0],[0,0,1]],faces=[[0,2,1],[0,1,3],[0,3,2],[1,2,3]])
            print('Python API checks passed')
            """);
        request.add("modules",JsonParser.parseString("[{\"name\":\"helpers\",\"code\":\"def twice(v): return v*2\"}]"));
        JsonObject args=request.deepCopy();args.remove("context");PythonTools.validateRequest(args);
        JsonObject plan=PythonProcess.run(request);
        check(plan.get("stdout").getAsString().contains("checks passed"),"Python math, colors, world reads, noise and modules");
        check(plan.getAsJsonArray("operations").size()==5,"consecutive placements coalesce without merging geometry operations");
        var blocks=plan.getAsJsonArray("operations").get(0).getAsJsonObject().getAsJsonObject("arguments").getAsJsonArray("blocks");
        check(blocks.size()==3&&blocks.get(0).getAsJsonObject().get("block").getAsString().contains("type=top"),"last write wins at duplicate position");
        check(plan.getAsJsonArray("warnings").size()==2,"two closed-source noise substitutes disclosed");
        JsonObject camera=JsonParser.parseString("{\"target\":\"4,5,6\",\"yaw_degrees\":123,\"pitch_degrees\":27,\"view_height\":24,\"width\":512,\"height\":768}").getAsJsonObject();
        var expanded=PythonTools.expand(plan,tools,"test",camera,false);
        check(expanded.size()==7&&expanded.get(4).name().equals(MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL)&&expanded.get(6).name().equals(MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL),"capture after four operations and final one");
        check(expanded.get(4).arguments().get("width").getAsInt()==512,"automatic capture has required arguments");
        check(expanded.get(4).arguments().equals(camera)&&expanded.get(6).arguments().equals(camera),"model camera parameters preserved for each single-view capture");
        reject(()->PythonTools.expand(plan,tools,"missing-camera",null,false),"edit plans require explicit camera before execution");
        check(PythonTools.expand(plan,tools,"preview",null,true).size()==5,"preview needs no camera and inserts no captures");
        JsonObject full=request("assert sandbox['unrestricted']\nassert isSelected(999,20,999)\nmc.set_block((999,20,999),blocks.stone)\nassert getBlock(999,20,999)==blocks.stone");
        full.getAsJsonObject("context").add("bounds",JsonParser.parseString("{\"unrestricted\":true}"));
        check(PythonProcess.run(full).getAsJsonArray("operations").size()==1,"full Python context permits far-away staged writes with no invented bounds");
        JsonObject fullRead=request("getBlock(999,20,999)");
        fullRead.getAsJsonObject("context").add("bounds",JsonParser.parseString("{\"unrestricted\":true}"));
        reject(()->PythonProcess.run(fullRead),"full permission still requires explicit read snapshots");
        JsonObject per=request("def generate(x,y,z):\n    return blocks.stone if x*x+y*y+z*z<=1 else None");per.addProperty("mode","per_block");
        check(PythonProcess.run(per).getAsJsonArray("operations").get(0).getAsJsonObject().getAsJsonObject("arguments").getAsJsonArray("blocks").size()==7,"per-block callback sphere");
        check(PythonProcess.run(request("assert floodFill(0,0,0,blocks.air)==1\nassert getBlock(0,0,0)==blocks.air")).getAsJsonArray("operations").size()==1,"flood fill sees staged edits");
        check(PythonProcess.run(request("assert openGaps(-1,-1,-1,1,1,1,1)==1\nassert getBlock(0,0,0)==blocks.air")).getAsJsonArray("operations").size()==1,"opening removes isolated cell");
        JsonObject closing=request("assert closeGaps(-1,-1,-1,1,1,1,1)==1\nassert getBlock(0,0,0)==blocks.stone");
        var world=closing.getAsJsonObject("context").getAsJsonObject("world");for(var entry:world.entrySet())entry.getValue().getAsJsonObject().addProperty("state",entry.getKey().equals("0,0,0")?"minecraft:air":"minecraft:stone");
        check(PythonProcess.run(closing).getAsJsonArray("operations").size()==1,"closing fills internal hole");
        for(String code:List.of("import os","print(mc.__class__)","print(set_block.__globals__)","open('test')","exec('print(1)')","mc.data={}","getBlock(10,0,0)","mc.set_block('~1,0,0',blocks.stone)","mc.set_block((0.1,0,0),blocks.stone)","mc.box((0,0,0),(1,1,1)); getBlock(0,0,0)","mc.set_block((0,0,0),blocks.stone); getLightLevel(1,0,0)","findClosestBlockToRGB(0,1)","for i in range(17): mc.box((0,0,0),(1,1,1))","while True: pass","a=[0]*100000000")) {
            reject(() -> PythonProcess.run(request(code)),"worker rejects unsafe, stale, unbounded or unsupported code: "+code);
        }
        JsonObject bad=plan.deepCopy();bad.getAsJsonArray("operations").get(0).getAsJsonObject().addProperty("name",PythonTools.EXECUTE);
        reject(()->PythonTools.expand(bad,tools,"bad",camera,false),"nested Python wrappers rejected before execution");
        JsonObject oversized=request("print(1)");oversized.remove("context");oversized.addProperty("code","x".repeat(65537));reject(()->PythonTools.validateRequest(oversized),"source length enforced");
        return checks;
    }
    private static JsonObject request(String code) {
        JsonObject request=new JsonObject();request.addProperty("code",code);
        JsonObject context=JsonParser.parseString("""
            {"bounds":{"min":[-2,-2,-2],"max":[2,2,2]},"anchors":{"origin":[0,0,0]},"catalog":{
            "minecraft:air":{"defaults":{},"properties":{},"tags":[]},
            "minecraft:stone":{"defaults":{},"properties":{},"tags":["test:rock"]},
            "minecraft:stone_slab":{"defaults":{"type":"bottom"},"properties":{"type":["bottom","top","double"]},"tags":[]}},
            "colors":{"minecraft:stone":8421504},"solid_states":["minecraft:stone"],"heightmap":{"0,0":1},"warnings":[]}
            """).getAsJsonObject();
        JsonObject world=new JsonObject();for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++) {
            JsonObject cell=new JsonObject();cell.addProperty("state",x==0&&y==0&&z==0?"minecraft:stone":"minecraft:air");cell.addProperty("light",12);cell.addProperty("block_light",2);cell.addProperty("sky_light",12);world.add(x+","+y+","+z,cell);
        }
        context.add("world",world);request.add("context",context);return request;
    }
    private static void check(boolean value,String message) {checks++;if(!value)throw new AssertionError(message);}
    private interface Action {void run() throws Exception;}
    private static void reject(Action action,String message) throws Exception {try{action.run();}catch(IllegalArgumentException e){checks++;return;}throw new AssertionError(message);}
    private PythonRegressionTests() {}
}
