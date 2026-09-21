package com.tico.mineagent;

import com.google.gson.*;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import com.tico.mineagent.agent.AgentMeshTools;
import com.tico.mineagent.agent.AgentToolMetadata;
import com.tico.mineagent.geometry.mesh.*;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.MeshData.Face;

/** Pure geometry/schema/asset regressions. No game world or provider required. */
public final class MeshRegressionTests {
    private static int checks;
    public static int run() throws Exception {
        ShapeMeshes.ShapeData d=new ShapeMeshes.ShapeData();d.radius=1;d.innerRadius=.5;d.segments=8;
        for(String type:ShapeMeshes.TYPES) {
            MeshData m=ShapeMeshes.create(type,d);check(m.vertices().size()>=4&&!m.faces().isEmpty(),"shape "+type);
            m.requireClosed();checks++;
            check(m.min().x()<m.max().x()&&m.min().y()<m.max().y()&&m.min().z()<m.max().z(),"nonzero bounds "+type);
        }
        MeshData cube=ShapeMeshes.create("box",d);MeshVolume volume=new MeshVolume(cube);
        check(volume.contains(.1,.2,.3,0),"cube interior");check(!volume.contains(1.1,0,0,0),"cube exterior");
        check(!volume.contains(0,0,0,.1)&&volume.contains(.95,0,0,.1),"hollow shell excludes center");
        MeshData moved=cube.transform(new Point(10,20,30),new Point(2,1,3),new Point(90,0,0));
        near(moved.min().x(),7,"rotation after scale");near(moved.max().z(),32,"translation after rotation");
        MeshData ring=ShapeMeshes.create("ring",d);check(!new MeshVolume(ring).contains(0,0,0,0),"ring hole survives voxel occupancy");
        var hull=SurfaceMeshes.hull(List.of(new Point(0,0,0),new Point(2,0,0),new Point(0,2,0),new Point(0,0,2),new Point(.2,.2,.2)));
        check(new MeshVolume(hull).contains(.1,.1,.1,0),"incremental hull interior");
        check(!new MeshVolume(hull).contains(1.5,1.5,1.5,0),"hull excludes points outside planes");
        List<Point> grid=List.of(new Point(0,0,0),new Point(2,0,0),new Point(0,0,2),new Point(2,0,2));
        for(String mode:List.of("bilinear","catmull_rom","bezier")) {
            var mesh=SurfaceMeshes.create(mode,grid,2,2,4,1,"y");check(new MeshVolume(mesh).contains(1,-.5,1,0),"thick "+mode);
        }
        List<Point> polygon=List.of(new Point(0,0,0),new Point(2,0,0),new Point(2,0,1),new Point(1,0,1),new Point(1,0,2),new Point(0,0,2));
        MeshVolume concave=new MeshVolume(SurfaceMeshes.create("surface",polygon,2,2,4,1,"y"));
        check(concave.contains(.5,-.5,1.5,0)&&!concave.contains(1.5,-.5,1.5,0),"concave polygon ear clipping");
        check(SurfaceMeshes.create("triangle_fan",List.of(grid.get(0),grid.get(1),grid.get(3),grid.get(2)),2,2,1,1,"y").faces().size()>2,"triangle fan");
        check(SurfaceMeshes.create("triangle_strip",grid,2,2,1,1,"y").faces().size()>2,"triangle strip");
        reject(()->SurfaceMeshes.hull(grid),"coplanar hull rejected");
        reject(()->new MeshData(grid,List.of(new Face(0,1,99))),"invalid mesh index");
        reject(()->cube.transform(new Point(0,0,0),new Point(-1,1,1),new Point(0,0,0)),"negative scale");
        int r=8,n=r*r*r;BitSet full=new BitSet(n),bottom=new BitSet(n);full.set(0,n);
        for(int x=0;x<r;x++)for(int y=0;y<r/2;y++)for(int z=0;z<r;z++)bottom.set((x*r+y)*r+z);
        var candidates=List.of(new MeshFitter.Candidate("full",full),new MeshFitter.Candidate("bottom",bottom));
        check(MeshFitter.choose(bottom,candidates)==1,"exact slab beats full block");
        check(MeshFitter.choose(full,candidates)==0,"full target selects full cube");
        check(MeshFitter.choose(new BitSet(),candidates)==-1,"empty target places nothing");
        var fitted=MeshFitter.fit(cube,-1,-1,-1,0,0,0,8,0,candidates,false);
        check(fitted.cells().size()==8&&fitted.cells().stream().allMatch(c->c.candidate()==0),"cube fit gives eight full cells");
        var clipped=MeshFitter.fit(cube,0,0,0,0,0,0,8,0,candidates,false);check(clipped.cells().size()==1,"fit only visits supplied clipped bounds");
        var coarse=MeshFitter.voxelize(cube,-1,-1,-1,0,0,0,0,false);
        check(coarse.cells().size()==8&&coarse.samples()==8,"coarse mode uses one sample per block, not sub-block fitting");
        check(MeshFitter.voxelize(cube,0,0,0,0,0,0,0,false).cells().size()==1,"coarse mode obeys clipped bounds");
        check(MeshFitter.voxelize(cube,-1,-1,-1,0,0,0,.1,false).cells().isEmpty(),"thin shell can disappear in coarse mode");
        var single=ShapeMeshes.inscribe(cube,new Point(10,70,20),new Point(11,71,21));
        check(MeshFitter.voxelize(single,10,70,20,10,70,20,0,false).cells().size()==1,"inclusive single-block box survives consolidation");
        var nonuniform=ShapeMeshes.inscribe(cube,new Point(-3,0,-2),new Point(2,2,1));
        check(MeshFitter.voxelize(nonuniform,-3,0,-2,1,1,0,0,false).cells().size()==30,"inclusive box has exact requested dimensions");
        reject(()->MeshFitter.voxelize(cube,0,0,0,100,100,100,0,false),"coarse traversal budget enforced");
        reject(()->MeshFitter.voxelize(cube,1,0,0,0,0,0,0,false),"inverted coarse bounds rejected");
        reject(()->MeshFitter.voxelize(cube,0,0,0,0,0,0,-1,false),"invalid coarse shell rejected");
        reject(()->ShapeMeshes.inscribe(cube,new Point(0,0,0),new Point(0,1,1)),"zero-volume bbox rejected");
        reject(()->MeshFitter.fit(cube,0,0,0,100,100,100,16,0,candidates,false),"oversized fit rejected before traversal");
        int count=0;for(String t:MeshMaterials.TYPES)count+=MeshMaterials.properties(t).size();check(count==70,"70 reference template configurations");
        var black=com.tico.mineagent.palette.Oklab.of(0);var white=com.tico.mineagent.palette.Oklab.of(0xffffff);
        near(black.l(),0,"Oklab black");near(white.l(),1,"Oklab white");
        var red=com.tico.mineagent.palette.Oklab.of(0xff0000);near(red.l(),.6279553606,"Oklab red reference L");near(red.a(),.2248630611,"Oklab red reference a");
        MeshData.Texture texture=new MeshData.Texture(2,2,new int[]{0xff0000,0xff0000,0xff0000,0xff0000});check(texture.sample(.5,.5)==0xff0000,"texture sampling");
        var dir=Files.createTempDirectory("mineagent-model-test");Files.writeString(dir.resolve("colors.mtl"),"newmtl red\nKd 1 0 0\n");
        Files.writeString(dir.resolve("triangle.obj"),"mtllib colors.mtl\nv 0 0 0\nv 1 0 0\nv 0 1 0\nusemtl red\nf -3 -2 -1\n");
        MeshData obj=new ModelAssetReader(dir).read("triangle.obj");check(obj.faces().getFirst().rgb()==0xff0000,"OBJ negative indices and MTL color");
        reject(obj::requireClosed,"open solid mesh rejected");
        check(new MeshVolume(obj).color(.2,.2,.1)==0xff0000,"nearest face material sampling");
        reject(()->new ModelAssetReader(dir).read("../outside.obj"),"OBJ path traversal");
        Files.writeString(dir.resolve("bad.obj"),"v NaN 0 0\nf 1 1 1\n");reject(()->new ModelAssetReader(dir).read("bad.obj"),"nonfinite OBJ values");
        for(var tool:AgentMeshTools.tools()) {
            var metadata=AgentToolMetadata.forName(tool.name());check(metadata.countedOperation()&&metadata.worldChanging()&&metadata.sandboxRequired(),"mesh tool batch classification "+tool.name());
            JsonObject invalid=new JsonObject();invalid.addProperty("origin","~,0,0");
            reject(()->AgentMeshTools.validate(invalid,tool.inputSchema(),"arguments"),"invalid/incomplete tool input "+tool.name());
        }
        var fitTool=AgentMeshTools.tools().stream().filter(t->t.name().equals("mineagent_mesh_fit")).findFirst().orElseThrow();
        JsonObject valid=JsonParser.parseString("{\"origin\":\"@origin\",\"vertices\":[[0,0,0],[1,0,0],[0,1,0]],\"faces\":[[0,1,2]]}").getAsJsonObject();
        AgentMeshTools.validate(valid,fitTool.inputSchema(),"arguments");checks++;
        valid.addProperty("surprise",true);reject(()->AgentMeshTools.validate(valid,fitTool.inputSchema(),"arguments"),"unknown schema fields rejected");
        valid.remove("surprise");
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var registries=net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
        var context=net.minecraft.commands.CommandBuildContext.simple(registries,net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
        var templates=MeshMaterials.templates(context,MeshMaterials.TYPES,java.util.Map.of(),8);
        check(templates.size()>=69&&templates.size()<=70,"actual vanilla shape templates parse and have sampled geometry");
        for(var t:templates)check(!t.mask().occupied().isEmpty(),"nonempty actual state "+t.type());
        var toolRegistry=com.tico.mineagent.agent.MineAgentToolRegistry.create(context);
        check(toolRegistry.tools().size()==41,"41 shared tools including depth and section capture");
        for(String retired:List.of("box_corners","box_origin","ellipsoid_center","ellipsoid_box","cylinder","model_import","mesh_texture"))
            check(toolRegistry.tools().stream().noneMatch(t->t.name().equals("mineagent_"+retired)),"retired tool removed: "+retired);
        check(toolRegistry.tools().stream().map(t->t.name()).distinct().count()==toolRegistry.tools().size(),"tool names remain unique");
        String shapeTool="mineagent_shape_generate",meshTool="mineagent_mesh_fit";
        for(String input:List.of(
                "{\"shape\":\"box\",\"pos1\":\"@origin\",\"pos2\":\"@origin+2,3,4\",\"block\":\"minecraft:air\"}",
                "{\"shape\":\"sphere\",\"origin\":\"0,70,0\",\"refine\":true,\"resolution\":8,\"variants\":[\"full\",\"wall\"]}",
                "{\"shape\":\"sphere\",\"pos1\":\"0,70,0\",\"pos2\":\"3,72,6\",\"refine\":true}")) {
            AgentMeshTools.validateArguments(shapeTool,JsonParser.parseString(input).getAsJsonObject());checks++;
        }
        for(String input:List.of(
                "{\"shape\":\"box\"}",
                "{\"shape\":\"box\",\"pos1\":\"0,0,0\"}",
                "{\"shape\":\"box\",\"pos1\":\"0,0,0\",\"pos2\":\"1,1,1\",\"origin\":\"0,0,0\"}",
                "{\"shape\":\"cone\",\"pos1\":\"0,0,0\",\"pos2\":\"1,1,1\"}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"resolution\":16}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"variants\":[\"stairs\"]}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"block\":\"minecraft:stone\",\"refine\":true}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"block\":\"minecraft:stone\",\"coloring\":true}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"materials\":{\"wall\":\"minecraft:andesite_wall\"}}",
                "{\"shape\":\"box\",\"origin\":\"0,0,0\",\"uniform_color\":\"#ffffff\"}"))
            reject(()->AgentMeshTools.validateArguments(shapeTool,JsonParser.parseString(input).getAsJsonObject()),"ambiguous or ineffective shape options rejected");
        AgentMeshTools.validateArguments(meshTool,JsonParser.parseString("{\"origin\":\"@origin\",\"model_file\":\"statue.obj\",\"refine\":true,\"coloring\":true}").getAsJsonObject());checks++;
        AgentMeshTools.validateArguments(meshTool,valid);checks++;
        reject(()->AgentMeshTools.validateArguments(meshTool,JsonParser.parseString("{\"origin\":\"0,0,0\"}").getAsJsonObject()),"mesh input required");
        JsonObject mixed=valid.deepCopy();mixed.addProperty("model_file","statue.obj");
        reject(()->AgentMeshTools.validateArguments(meshTool,mixed),"OBJ and inline geometry cannot be mixed");
        for(String name:AgentMeshTools.NAMES)check(toolRegistry.tools().stream().anyMatch(t->t.name().equals(name)),"registered MCP tool "+name);
        var defaultTemplates=MeshMaterials.templates(context,List.of("full","slab","stairs","wall"),java.util.Map.of(),8);
        var actualCube=MeshFitter.fit(cube,0,0,0,0,0,0,8,0,defaultTemplates.stream().map(MeshMaterials.Template::mask).toList(),false);
        check(actualCube.cells().size()==1&&defaultTemplates.get(actualCube.cells().getFirst().candidate()).type().equals("full"),"actual voxel masks fit full cube");
        var detailedTemplates=MeshMaterials.templates(context,List.of("full","slab","stairs","wall"),java.util.Map.of(),16);
        MeshData sphere=ShapeMeshes.create("sphere",new ShapeMeshes.ShapeData());
        var sphereFit=MeshFitter.fit(sphere,-4,-4,-4,3,3,3,16,0,detailedTemplates.stream().map(MeshMaterials.Template::mask).toList(),false);
        check(!sphereFit.cells().isEmpty()&&sphereFit.cells().size()<512,"default sphere completes within fitting budget");
        check(sphereFit.cells().stream().anyMatch(c->!detailedTemplates.get(c.candidate()).type().equals("full")),"curved boundary chooses actual non-full shapes");
        var ramp=SurfaceMeshes.create("bilinear",List.of(new Point(0,1,0),new Point(4,3,0),new Point(0,1,2),new Point(4,3,2)),2,2,2,1,"y");
        var rampFit=MeshFitter.fit(ramp,0,0,0,3,2,1,16,0,detailedTemplates.stream().map(MeshMaterials.Template::mask).toList(),false);
        check(!rampFit.cells().isEmpty()&&rampFit.cells().stream().anyMatch(c->!detailedTemplates.get(c.candidate()).type().equals("full")),"2:1 ramp uses partial shapes at fixed world scale");
        var coarseRamp=MeshFitter.voxelize(ramp,0,0,0,3,2,1,0,false);
        check(!coarseRamp.cells().isEmpty()&&coarseRamp.cells().stream().allMatch(c->c.candidate()==0),"same ramp supports coarse single-state generation");
        check(coarseRamp.samples()*4096==rampFit.samples(),"refinement toggles sampling cost for the same geometry");
        var catalog=com.tico.mineagent.palette.BlockPaletteIndex.load();
        var colorResult=catalog.query("color","#ff0000","",8);
        check(!colorResult.matches().isEmpty()&&colorResult.matches().stream().allMatch(m->m.reason().startsWith("Oklab distance")),"palette queries use shared perceptual metric");
        check(colorResult.matches().stream().allMatch(m->m.score()<2),"construction penalties use Oklab units");
        var colored=new MeshMaterials(.8,List.of("minecraft:red_concrete"));
        var fullTemplate=defaultTemplates.stream().filter(t->t.type().equals("full")).findFirst().orElseThrow();
        check(colored.color(fullTemplate,new MeshFitter.Cell(0,0,0,0,1,0xff0000)).is(net.minecraft.world.level.block.Blocks.RED_CONCRETE),"bundled palette coloring respects whitelist");
        return checks;
    }
    private static void near(double a,double b,String label){check(Math.abs(a-b)<1e-6,label+": "+a);}
    private static void check(boolean condition,String label){if(!condition)throw new AssertionError(label);checks++;}
    private static void reject(Checked action,String label)throws Exception{try{action.run();}catch(IllegalArgumentException|java.io.IOException expected){checks++;return;}throw new AssertionError(label);}
    @FunctionalInterface private interface Checked{void run()throws Exception;}
}
