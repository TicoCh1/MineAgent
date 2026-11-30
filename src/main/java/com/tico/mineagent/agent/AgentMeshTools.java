package com.tico.mineagent.agent;

import com.google.gson.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import com.tico.mineagent.geometry.*;
import com.tico.mineagent.geometry.mesh.*;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.MeshData.Face;
import com.tico.mineagent.mask.AgentMask;
import com.tico.mineagent.mask.AgentMaskResolver;
import com.tico.mineagent.project.MineAgentProjectStore;

/** Three unified headless MoreScript-style entry points, using MineAgent's sole tool/edit path. */
public final class AgentMeshTools {
    public static final List<String> NAMES=List.of("mineagent_shape_generate","mineagent_surface_generate","mineagent_mesh_fit");
    public static List<AgentTool> tools() {
        List<AgentTool> out=new ArrayList<>();
        for(String name:NAMES) {
            JsonObject schema=schema(name);
            String description=switch(name) {
                case "mineagent_shape_generate" -> "Model a coherent analytic solid from parameters: sphere, box, octahedron, cylinder, supersphere, supercylinder, capsule, tube, pyramid, icosahedron, ring or cone. MineAgent performs voxelization and full/non-full block fitting; prefer this over per-block solid-generation loops.";
                case "mineagent_surface_generate" -> "Model curved roofs, ribbons, skins and hulls from sparse control geometry: surface XZ polygon, convex hull, triangle strip/fan, bilinear, Catmull-Rom or Bezier control net. Points are local offsets from explicit origin; MineAgent performs surface construction and voxelization.";
                default -> "Model a custom closed solid from an inline triangle mesh or project-local OBJ/MTL/UV asset. Supply model_file OR vertices/faces; MineAgent performs voxelization, so do not rasterize the mesh with set_block loops. coloring=true enables texture/material/face_colors matching with Oklab and shape_weight; use palette evidence for material IDs.";
            };
            description+=" refine=false (default) samples mesh occupancy at block centers with one block state; refine=true fits non-full block shapes. All writes clip to the sandbox/world, use one history record, and count as one operation requiring capture cadence. preview=true returns bounded wireframe data without placing blocks but still counts for batch policy. Default resolution 16; fitting is sample/time-budgeted. Ordinary neighbor updates may change connected/functional states; inspect the next synchronized capture.";
            out.add(new AgentTool(name,description,schema,false,(context,args)->{validateArguments(name,args);return execute(name,context,args);}));
        }
        return List.copyOf(out);
    }
    private static JsonObject schema(String name) {
        JsonObject p=new JsonObject();
        p.add("origin",str("Absolute integer x,y,z or @anchor+dx,dy,dz. No ~. Mesh/control vertices are continuous local offsets from this origin."));
        p.add("scale",vector("Positive local X,Y,Z scale. Default [1,1,1]."));
        p.add("rotation",vector("Degrees [yaw about Y,pitch about X,roll about Z], applied after scale. Default [0,0,0]."));
        p.add("translation",vector("Additional continuous block-space offset after rotation; default [0,0,0]."));
        p.add("preview",bool("Return mesh wireframe and candidate metadata without world writes. Default false."));
        p.add("refine",bool("Default false: sample block centers with one state. True: fit sub-block geometry with slabs/stairs/walls and other enabled variants."));
        p.add("block",str("Exact output block state for refine=false and coloring=false; default minecraft:stone. Mutually exclusive with materials. NBT is not supported."));
        p.add("resolution",integer("Only for refine=true. Per-axis fitting samples: 8,16,32. Default 16.",8,32));
        p.add("hollow_thickness",number("Interior shell thickness in world blocks; 0 means solid. Default 0.",0,64));
        p.add("variants",array(enumeration(MeshMaterials.TYPES,"Shape category"),1,8,"Only for refine=true. Enabled shape categories; default full,slab,stairs,wall. Functional/thin states are opt-in."));
        JsonObject materials=new JsonObject();for(String t:MeshMaterials.TYPES)materials.add(t,str("Bare registered block ID for "+t+"; geometry states are selected automatically."));p.add("materials",object(materials));
        p.add("mask",str("Optional named target mask. Empty means all sandbox positions."));
        p.add("coloring",bool("Enable bundled-palette Oklab texture/material matching; default false."));
        p.add("shape_weight",number("0..1: preference for retaining geometry over nearest full-block color; default .8.",0,1));
        p.add("allowed_blocks",array(str("Exact minecraft:block_id eligible for coloring"),0,256,"Optional material whitelist; [] uses eligible bundled colors."));
        p.add("uniform_color",str("Optional #RRGGBB overriding mesh texture/material colors when coloring is enabled."));
        if(name.equals("mineagent_shape_generate")) {
            p.add("pos1",str("First inclusive bbox corner; box/sphere only. Supply pos1 AND pos2 instead of origin/scale/rotation/translation/parameters."));
            p.add("pos2",str("Second inclusive bbox corner; box/sphere only. Sphere becomes an inscribed ellipsoid."));
            p.add("shape",enumeration(ShapeMeshes.TYPES,"Shape type"));
            JsonObject s=new JsonObject();
            for(String key:List.of("radius","height","exponent","inner_radius","base_size","major_radius","minor_radius","bottom_radius"))s.add(key,number("Shape parameter "+key+". Defaults documented in the mesh API.",.01,512));
            s.add("top_radius",number("Cone top radius; 0 makes a point. Default 0.",0,512));
            for(String k:List.of("segments","ring_segments","tube_segments"))s.add(k,integer("Mesh segment count",4,48));s.add("sides",integer("Pyramid base sides",3,16));
            p.add("parameters",object(s));
            return object(p,"shape");
        }
        if(name.equals("mineagent_surface_generate")) {
            p.add("mode",enumeration(SurfaceMeshes.MODES,"Control-point modelling mode"));
            p.add("points",array(vector("Local control point"),3,256,"Ordered points; grids use row-major order."));
            p.add("rows",integer("Control-net rows",2,16));p.add("columns",integer("Control-net columns",2,16));
            p.add("subdivisions",integer("Evaluated grid subdivisions; default 8.",1,32));
            p.add("thickness",number("Surface extrusion thickness; default 1. Ignored for convex hull.",.01,64));
            p.add("thickness_axis",enumeration(List.of("normal","y"),"Extrude along negative averaged normal or negative Y. Default y."));
            return object(p,"origin","mode","points");
        }
        p.add("model_file",str("OBJ path relative to the active project's models directory. MTL/textures must stay inside that directory. Mutually exclusive with inline input."));
        p.add("vertices",array(vector("Local mesh vertex"),3,8192,"Inline mesh vertices."));
        p.add("faces",array(array(integer("Zero-based vertex index",0,8191),3,3,"Triangle"),1,16384,"Closed mesh triangles; use surface generation for open surfaces."));
        p.add("face_colors",array(str("#RRGGBB"),1,16384,"Optional one RGB color per triangle."));
        return object(p,"origin");
    }
    /** Validate mutually exclusive inputs before dispatch-dependent preparation. */
    public static void validateArguments(String name,JsonObject a) {
        if(!NAMES.contains(name))throw new IllegalArgumentException("Unknown mesh tool: "+name);
        validate(a,schema(name),"arguments");
        boolean refine=bool(a,"refine",false),colors=bool(a,"coloring",false);
        if(!refine&&(a.has("resolution")||a.has("variants")))throw new IllegalArgumentException("resolution and variants require refine=true.");
        if(a.has("block")&&(refine||colors||a.has("materials")))throw new IllegalArgumentException("block requires refine=false, coloring=false and no materials.");
        if(!refine&&a.has("materials")&&a.getAsJsonObject("materials").keySet().stream().anyMatch(k->!k.equals("full")))
            throw new IllegalArgumentException("Non-full materials require refine=true.");
        if(!colors&&(a.has("shape_weight")||a.has("allowed_blocks")||a.has("uniform_color")))
            throw new IllegalArgumentException("shape_weight, allowed_blocks and uniform_color require coloring=true.");
        if(name.equals("mineagent_shape_generate")) {
            if(a.has("pos1")||a.has("pos2")) {
                if(!a.has("pos1")||!a.has("pos2")||!List.of("box","sphere").contains(text(a,"shape","")))
                    throw new IllegalArgumentException("Bounding-box input requires pos1 and pos2 with shape=box or sphere.");
                for(String key:List.of("origin","parameters","scale","rotation","translation"))if(a.has(key))
                    throw new IllegalArgumentException("Bounding-box input cannot be combined with "+key);
            } else if(!a.has("origin"))throw new IllegalArgumentException("Supply origin or both pos1 and pos2.");
        }
        if(name.equals("mineagent_mesh_fit")) {
            if(a.has("model_file")) {
                if(a.has("vertices")||a.has("faces")||a.has("face_colors"))throw new IllegalArgumentException("model_file and inline mesh input are mutually exclusive.");
            } else if(!a.has("vertices")||!a.has("faces"))throw new IllegalArgumentException("Supply model_file or both vertices and faces.");
        }
    }

    private static AgentToolOutput execute(String name,AgentToolContext context,JsonObject a) throws Exception {
        if(!context.sandbox().canEdit())throw new IllegalStateException("Select a complete MineAgent sandbox first.");
        ServerLevel level=(ServerLevel)context.player().level();
        if(!level.getServer().isSameThread())throw new IllegalStateException("Mesh tool preparation and application require server dispatch.");
        List<String> warnings=new ArrayList<>();
        var origin=GeometryParameterParser.parseBlockPos(context.player().blockPosition(),context.sandbox(),text(a,"origin","0,0,0"));warnings.addAll(origin.warnings());
        Point offset=point(a,"translation",new Point(0,0,0)),anchor=new Point(origin.pos().getX(),origin.pos().getY(),origin.pos().getZ()).add(offset);
        MeshData mesh=source(name,context,a,warnings);
        if(a.has("uniform_color")) {int rgb=rgb(a.get("uniform_color").getAsString());mesh=new MeshData(mesh.vertices(),mesh.faces().stream().map(f->new Face(f.a(),f.b(),f.c(),rgb)).toList());}
        mesh=mesh.transform(anchor,point(a,"scale",new Point(1,1,1)),point(a,"rotation",new Point(0,0,0)));
        boolean refine=bool(a,"refine",false);
        int resolution=integer(a,"resolution",16);if(resolution!=8&&resolution!=16&&resolution!=32)throw new IllegalArgumentException("resolution must be 8,16,32.");
        List<String> enabled=!refine?List.of("full"):a.has("variants")?strings(a.getAsJsonArray("variants")):List.of("full","slab","stairs","wall");
        if(new java.util.HashSet<>(enabled).size()!=enabled.size())throw new IllegalArgumentException("Duplicate variant categories.");
        Map<String,String> materials=new LinkedHashMap<>();if(a.has("materials"))for(var e:a.getAsJsonObject("materials").entrySet())materials.put(e.getKey(),e.getValue().getAsString());
        List<MeshMaterials.Template> templates;
        if(refine)templates=MeshMaterials.templates(context.registryAccess(),enabled,materials,resolution);
        else {
            BlockState state=MeshMaterials.parse(context.registryAccess(),text(a,"block",materials.getOrDefault("full","minecraft:stone")));
            templates=List.of(new MeshMaterials.Template("full",state,new MeshFitter.Candidate("coarse",new java.util.BitSet())));
        }
        boolean colors=bool(a,"coloring",false);
        boolean hasColors=mesh.faces().stream().anyMatch(f->f.rgb()>=0||f.texture()!=null);
        if(colors&&!hasColors)throw new IllegalArgumentException("Coloring requires OBJ materials/textures, face_colors or uniform_color.");
        if(enabled.stream().anyMatch(t->List.of("piston","trapdoor","daylight_detector").contains(t)))warnings.add("Functional shape variants are enabled; redstone or neighbor updates may change their state.");
        MeshMaterials palette=colors?new MeshMaterials(decimal(a,"shape_weight",.8),a.has("allowed_blocks")?strings(a.getAsJsonArray("allowed_blocks")):List.of()):null;
        JsonObject info=new JsonObject();info.addProperty("vertices",mesh.vertices().size());info.addProperty("triangles",mesh.faces().size());info.addProperty("shape_candidates",templates.size());info.addProperty("refine",refine);info.addProperty("resolution",refine?resolution:1);info.addProperty("coloring",colors);
        info.add("mesh_min",json(mesh.min()));info.add("mesh_max",json(mesh.max()));
        if(bool(a,"preview",false)) {
            JsonObject out=new JsonObject();out.addProperty("preview",true);out.addProperty("changed",0);out.add("mesh",info);
            JsonArray edges=new JsonArray();int n=Math.min(128,mesh.faces().size());
            for(int i=0;i<n;i++){Face f=mesh.faces().get(i);JsonArray tri=new JsonArray();tri.add(json(mesh.vertices().get(f.a())));tri.add(json(mesh.vertices().get(f.b())));tri.add(json(mesh.vertices().get(f.c())));edges.add(tri);}
            out.add("wireframe_triangles",edges);out.addProperty("wireframe_truncated",mesh.faces().size()>n);out.add("warnings",jsonStrings(warnings));
            out.add("notes",jsonStrings(List.of("Preview only; no world blocks were applied. Wireframe coordinates describe the requested geometry before clipping.")));return AgentToolOutput.ok(out);
        }
        BlockPos min=new BlockPos((int)Math.floor(mesh.min().x()),(int)Math.floor(mesh.min().y()),(int)Math.floor(mesh.min().z()));
        BlockPos max=new BlockPos(Math.max(min.getX(),(int)Math.ceil(mesh.max().x())-1),Math.max(min.getY(),(int)Math.ceil(mesh.max().y())-1),Math.max(min.getZ(),(int)Math.ceil(mesh.max().z())-1));
        var region=EditRegionLimiter.clipBox(level,context.sandbox(),min,max,warnings,name);
        String maskName=text(a,"mask","");AgentMask mask=maskName.isBlank()?null:AgentMaskResolver.resolveNamed(context.sandbox(),context.registryAccess(),maskName);
        // Shape/registry preparation above runs on the server; expensive occupancy and color scoring use snapshots only.
        MeshData preparedMesh=mesh;
        double shell=decimal(a,"hollow_thickness",0);
        var sandbox=context.sandbox();
        BlockPos boundaryMin=sandbox.editMin(),boundaryMax=sandbox.editMax();
        var permission=sandbox.permissionMode();String project=sandbox.activeProjectId();
        long routeRevision=com.tico.mineagent.server.ServerAgentRouter.revision(context.player().getUUID());
        var planning=AgentBackgroundTasks.submit(()-> {
            Map<BlockPos,BlockState> plan=new LinkedHashMap<>();Map<String,Integer> counts=new LinkedHashMap<>();
            if(region.hasBlocks()) {
                var r=refine?MeshFitter.fit(preparedMesh,region.min().getX(),region.min().getY(),region.min().getZ(),region.max().getX(),region.max().getY(),region.max().getZ(),resolution,shell,templates.stream().map(MeshMaterials.Template::mask).toList(),colors)
                        :MeshFitter.voxelize(preparedMesh,region.min().getX(),region.min().getY(),region.min().getZ(),region.max().getX(),region.max().getY(),region.max().getZ(),shell,colors);
                info.addProperty("visited_cells",r.visited());info.addProperty("sample_budget_used",r.samples());
                for(var cell:r.cells()){var t=templates.get(cell.candidate());BlockState state=palette==null?t.state():palette.color(t,cell);plan.put(new BlockPos(cell.x(),cell.y(),cell.z()),state);counts.merge(t.type(),1,Integer::sum);}
            }
            info.addProperty("planned_blocks",plan.size());JsonObject chosen=new JsonObject();counts.forEach(chosen::addProperty);info.add("fitted_shape_counts",chosen);
            return plan;
        });
        var output=new java.util.concurrent.CompletableFuture<AgentToolOutput>();
        var active=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<?>>(planning);
        output.whenComplete((value,error)-> {if(output.isCancelled()) active.get().cancel(true);});
        planning.whenComplete((plan,error)-> {
            if(error!=null){output.completeExceptionally(error);return;}
            com.tico.mineagent.util.ServerTasks.dispatch(level.getServer(),output,output::isCancelled,()-> {
                com.tico.mineagent.permission.MineAgentPermissions.requireBuild(context.player());
                if(level.getServer().getPlayerList().getPlayer(context.player().getUUID())!=context.player() || context.player().level()!=level
                        || sandbox.permissionMode()!=permission || !sandbox.editMin().equals(boundaryMin) || !sandbox.editMax().equals(boundaryMax)
                        || !sandbox.activeProjectId().equals(project) || com.tico.mineagent.server.ServerAgentRouter.revision(context.player().getUUID())!=routeRevision)
                    throw new IllegalStateException("Geometry plan cancelled because its player, sandbox, project or server route changed.");
                var edits=GeometryEditService.placeMeshAsync(context.player(),level,sandbox,plan,mask,region.skippedOutsideSandbox(),region.skippedOutsideWorld(),warnings,name);
                var mapped=AgentToolOutput.deferred(edits,result-> {
                    AgentToolOutput out=MineAgentToolRegistry.editOutputWithStructureImpact(context,result,name,plan.values().stream().anyMatch(BlockState::isAir));out.content().add("mesh",info);
                    out.content().add("notes",jsonStrings(List.of("Geometry adapted from MoreScript; CPU occupancy/color planning runs in a bounded worker pool, with server-thread shape snapshots and tick-budgeted block placement.","Clipped/skipped counts before fitting refer to bounding-box cells. Unselected mesh cells are left unchanged.",colors?"Colors use the bundled palette with Oklab distance; texture means are not multi-view rendered appearance.":"Explicit/default material palette used.","Normal Minecraft updates remain enabled. Capture after this operation before further edits.")));
                    return out;
                }).completion();
                active.set(mapped);
                if(output.isCancelled()) mapped.cancel(false);
                mapped.whenComplete((value,failure)-> {if(failure!=null)output.completeExceptionally(failure);else output.complete(value);});
            });
        });
        return AgentToolOutput.deferred(output);
    }
    private static MeshData source(String name,AgentToolContext context,JsonObject a,List<String> warnings) throws Exception {
        if(name.equals("mineagent_shape_generate")) {
            var d=new ShapeMeshes.ShapeData();JsonObject p=a.has("parameters")?a.getAsJsonObject("parameters"):new JsonObject();
            d.radius=decimal(p,"radius",d.radius);d.height=decimal(p,"height",d.height);d.exponent=decimal(p,"exponent",d.exponent);d.innerRadius=decimal(p,"inner_radius",d.innerRadius);d.baseSize=decimal(p,"base_size",d.baseSize);
            d.ringMajorR=decimal(p,"major_radius",d.ringMajorR);d.ringMinorR=decimal(p,"minor_radius",d.ringMinorR);d.coneTopR=decimal(p,"top_radius",d.coneTopR);d.coneBottomR=decimal(p,"bottom_radius",d.coneBottomR);
            d.segments=integer(p,"segments",d.segments);d.ringSegs=integer(p,"ring_segments",d.ringSegs);d.ringTubeSegs=integer(p,"tube_segments",d.ringTubeSegs);d.sides=integer(p,"sides",d.sides);
            MeshData shape=ShapeMeshes.create(a.get("shape").getAsString(),d);
            if(a.has("pos1")) {
                var first=GeometryParameterParser.parseBlockPos(context.player().blockPosition(),context.sandbox(),a.get("pos1").getAsString());
                var second=GeometryParameterParser.parseBlockPos(context.player().blockPosition(),context.sandbox(),a.get("pos2").getAsString());
                warnings.addAll(first.warnings());warnings.addAll(second.warnings());
                var lo=new Point(Math.min(first.pos().getX(),second.pos().getX()),Math.min(first.pos().getY(),second.pos().getY()),Math.min(first.pos().getZ(),second.pos().getZ()));
                var hi=new Point(Math.max(first.pos().getX(),second.pos().getX())+1.0,Math.max(first.pos().getY(),second.pos().getY())+1.0,Math.max(first.pos().getZ(),second.pos().getZ())+1.0);
                return ShapeMeshes.inscribe(shape,lo,hi);
            }
            return shape;
        }
        if(name.equals("mineagent_surface_generate"))return SurfaceMeshes.create(a.get("mode").getAsString(),points(a.getAsJsonArray("points")),integer(a,"rows",2),integer(a,"columns",2),integer(a,"subdivisions",8),decimal(a,"thickness",1),text(a,"thickness_axis","y"));
        if(a.has("model_file")) {
            if(a.has("vertices")||a.has("faces")||a.has("face_colors"))throw new IllegalArgumentException("model_file and inline mesh input are mutually exclusive.");
            Path project=MineAgentProjectStore.activeProjectRoot(context.player(),context.sandbox()).toRealPath();
            Path root=project.resolve("models");
            if(!java.nio.file.Files.isDirectory(root))throw new IllegalArgumentException("Place OBJ/MTL/textures in the active project's models directory: "+root);
            if(!root.toRealPath().startsWith(project))throw new IllegalArgumentException("The models directory must not resolve outside the active project.");
            return new ModelAssetReader(root).read(a.get("model_file").getAsString());
        }
        if(!a.has("vertices")||!a.has("faces"))throw new IllegalArgumentException("Supply model_file or both vertices and faces.");
        List<Point> vertices=points(a.getAsJsonArray("vertices"));List<Face> faces=new ArrayList<>();JsonArray colors=a.has("face_colors")?a.getAsJsonArray("face_colors"):null;
        if(colors!=null&&colors.size()!=a.getAsJsonArray("faces").size())throw new IllegalArgumentException("face_colors must have one entry per triangle.");
        for(JsonElement e:a.getAsJsonArray("faces")){JsonArray f=e.getAsJsonArray();faces.add(new Face(f.get(0).getAsInt(),f.get(1).getAsInt(),f.get(2).getAsInt(),colors==null?-1:rgb(colors.get(faces.size()).getAsString())));}
        return new MeshData(vertices,faces);
    }
    public static void validate(JsonElement v,JsonObject schema,String path) {
        if(v==null||v.isJsonNull())throw new IllegalArgumentException(path+" cannot be null.");String type=schema.get("type").getAsString();
        switch(type) {
            case "object" -> {if(!v.isJsonObject())throw new IllegalArgumentException(path+" must be an object.");JsonObject o=v.getAsJsonObject(),p=schema.getAsJsonObject("properties");for(var r:schema.getAsJsonArray("required"))if(!o.has(r.getAsString()))throw new IllegalArgumentException(path+" requires "+r.getAsString());for(var e:o.entrySet()){if(!p.has(e.getKey()))throw new IllegalArgumentException("Unknown field "+path+"."+e.getKey());validate(e.getValue(),p.getAsJsonObject(e.getKey()),path+"."+e.getKey());}}
            case "array" -> {if(!v.isJsonArray())throw new IllegalArgumentException(path+" must be an array.");JsonArray a=v.getAsJsonArray();if(a.size()<schema.get("minItems").getAsInt()||a.size()>schema.get("maxItems").getAsInt())throw new IllegalArgumentException(path+" has invalid length.");for(var e:a)validate(e,schema.getAsJsonObject("items"),path+"[]");}
            case "string" -> {if(!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isString()||v.getAsString().length()>4096)throw new IllegalArgumentException(path+" must be a string of at most 4096 characters.");if(v.getAsString().contains("~"))throw new IllegalArgumentException("Player-relative ~ syntax is forbidden.");}
            case "boolean" -> {if(!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isBoolean())throw new IllegalArgumentException(path+" must be boolean.");}
            default -> {if(!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException(path+" must be numeric.");double n=v.getAsDouble();if(!Double.isFinite(n)||n<schema.get("minimum").getAsDouble()||n>schema.get("maximum").getAsDouble()||(type.equals("integer")&&n!=Math.rint(n)))throw new IllegalArgumentException(path+" is outside the permitted numeric range.");}
        }
        if(schema.has("enum")&&!schema.getAsJsonArray("enum").contains(v))throw new IllegalArgumentException(path+" has an unsupported value.");
    }
    private static JsonObject str(String d){JsonObject s=new JsonObject();s.addProperty("type","string");s.addProperty("description",d);return s;}
    private static JsonObject bool(String d){JsonObject s=str(d);s.addProperty("type","boolean");return s;}
    private static JsonObject number(String d,double lo,double hi){JsonObject s=str(d);s.addProperty("type","number");s.addProperty("minimum",lo);s.addProperty("maximum",hi);return s;}
    private static JsonObject integer(String d,int lo,int hi){JsonObject s=number(d,lo,hi);s.addProperty("type","integer");return s;}
    private static JsonObject enumeration(List<String> values,String d){JsonObject s=str(d);s.add("enum",jsonStrings(values));return s;}
    private static JsonObject vector(String d){return array(number("Coordinate component",-30_000_000,30_000_000),3,3,d);}
    private static JsonObject array(JsonObject item,int min,int max,String d){JsonObject s=str(d);s.addProperty("type","array");s.add("items",item);s.addProperty("minItems",min);s.addProperty("maxItems",max);return s;}
    private static JsonObject object(JsonObject p,String... required){JsonObject s=new JsonObject();s.addProperty("type","object");s.add("properties",p);s.addProperty("additionalProperties",false);s.add("required",jsonStrings(List.of(required)));return s;}
    private static JsonArray jsonStrings(List<String> items){JsonArray a=new JsonArray();items.forEach(a::add);return a;}
    private static List<String> strings(JsonArray a){List<String> out=new ArrayList<>();a.forEach(e->out.add(e.getAsString()));return out;}
    private static JsonArray json(Point p){JsonArray a=new JsonArray();a.add(p.x());a.add(p.y());a.add(p.z());return a;}
    private static List<Point> points(JsonArray a){List<Point> p=new ArrayList<>();for(var e:a){JsonArray v=e.getAsJsonArray();p.add(new Point(v.get(0).getAsDouble(),v.get(1).getAsDouble(),v.get(2).getAsDouble()));}return p;}
    private static Point point(JsonObject a,String k,Point fallback){return a.has(k)?points(wrap(a.get(k))).getFirst():fallback;}
    private static JsonArray wrap(JsonElement e){JsonArray a=new JsonArray();a.add(e);return a;}
    private static double decimal(JsonObject a,String k,double fallback){return a.has(k)?a.get(k).getAsDouble():fallback;}
    private static int integer(JsonObject a,String k,int fallback){return a.has(k)?a.get(k).getAsInt():fallback;}
    private static String text(JsonObject a,String k,String fallback){return a.has(k)?a.get(k).getAsString():fallback;}
    private static boolean bool(JsonObject a,String k,boolean fallback){return a.has(k)?a.get(k).getAsBoolean():fallback;}
    private static int rgb(String value){if(!value.matches("#[0-9a-fA-F]{6}"))throw new IllegalArgumentException("Color must be #RRGGBB.");return Integer.parseInt(value.substring(1),16);}
    private AgentMeshTools() {}
}
