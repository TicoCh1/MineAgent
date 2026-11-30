package com.tico.mineagent;

import com.google.gson.*;
import com.tico.mineagent.agent.*;
import com.tico.mineagent.agent.python.PythonProcess;
import com.tico.mineagent.agent.python.PythonTools;
import com.tico.mineagent.capture.OrthographicView;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.geometry.GeometryParameterParser;
import com.tico.mineagent.geometry.mesh.*;
import com.tico.mineagent.geometry.mesh.MeshData.Face;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.mcp.McpBatchPolicy;
import com.tico.mineagent.palette.MaterialPalette;
import com.tico.mineagent.palette.BlockPaletteIndex;
import com.tico.mineagent.sandbox.SandboxSession;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.commands.arguments.blocks.BlockStateParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Offline prompt evaluation only. This bridge never creates a world, authenticates a
 * player, invokes production tool handlers, performs captures, or contacts a provider.
 * Registry/schema, material queries, batch policy and pure mesh math are production code.
 */
public final class PromptEvaluationBridge {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String SCOPE = "offline schema/palette/batch/pure-geometry validation; no world edits or rendered observations";
    private final Map<String, AgentTool> tools = new LinkedHashMap<>();
    private final CommandBuildContext build;

    private PromptEvaluationBridge() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var access = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        build = CommandBuildContext.simple(access, FeatureFlags.DEFAULT_FLAGS);
        for (AgentTool tool : MineAgentToolRegistry.create(build).tools()) tools.put(tool.name(), tool);
    }

    /** java ... PromptEvaluationBridge request.json response.json */
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected request.json response.json");
        JsonObject response;
        try {
            JsonObject request = JsonParser.parseString(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8)).getAsJsonObject();
            response = new PromptEvaluationBridge().dispatch(request);
        } catch (Exception failure) {
            response = base(); response.addProperty("ok", false); response.addProperty("error", failure.toString());
        }
        Path output = Path.of(args[1]).toAbsolutePath();
        Files.createDirectories(output.getParent());
        Files.writeString(output, JSON.toJson(response) + "\n", StandardCharsets.UTF_8);
    }

    /** Optional regression-suite integration; no production handlers or worlds are invoked. */
    public static int run() throws Exception { return new PromptEvaluationBridge().selftest().get("checks").getAsInt(); }

    private JsonObject dispatch(JsonObject request) throws Exception {
        return switch (text(request, "method", "")) {
            case "export" -> export(Path.of(request.get("directory").getAsString()));
            case "palette" -> paletteRequests(request);
            case "validate_batch" -> validateBatches(request);
            case "selftest" -> selftest();
            default -> throw new IllegalArgumentException("Unknown method; expected export, palette, validate_batch or selftest");
        };
    }

    private JsonObject export(Path directory) throws Exception {
        Files.createDirectories(directory);
        JsonArray catalog = new JsonArray();
        for (AgentTool tool : tools.values()) {
            JsonObject item = new JsonObject();
            item.addProperty("name", tool.name()); item.addProperty("description", tool.description());
            item.add("inputSchema", tool.inputSchema()); item.add("metadata", JSON.toJsonTree(tool.metadata()));
            catalog.add(item);
        }
        Files.writeString(directory.resolve("tool-catalog.json"), JSON.toJson(catalog) + "\n", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("baseline-system-prompt.txt"), AgentSystemPrompt.TEXT, StandardCharsets.UTF_8);
        JsonObject contract = base();
        contract.addProperty("schema_source", "MineAgentToolRegistry.create(CommandBuildContext) after Minecraft bootstrap");
        contract.addProperty("prompt_source", "AgentSystemPrompt.TEXT");
        contract.addProperty("palette_source", "MaterialPalette.load().query(arguments), production bundled analysis modes only");
        contract.addProperty("geometry_source", "AgentMeshTools.validateArguments, ShapeMeshes/SurfaceMeshes/MeshData; no fitting or block writes");
        contract.addProperty("batch_source", "McpBatchPolicy.validate(names, outstanding_operations)");
        contract.addProperty("ordinary_schema_validation", "Strict JSON types, required fields, enum/range/length and additionalProperties from exported schemas");
        contract.addProperty("not_validated", "Live permissions, world state, masks, side effects, synchronization, render quality, history, provider requests, model-file access");
        contract.addProperty("tool_count", tools.size());
        Files.writeString(directory.resolve("bridge-contract.json"), JSON.toJson(contract) + "\n", StandardCharsets.UTF_8);
        return contract;
    }

    private JsonObject palette(JsonObject arguments) {
        ordinarySchema(arguments, tools.get("mineagent_block_palette_query").inputSchema(), "arguments");
        String mode = text(arguments, "mode", "materials");
        if (!Set.of("materials", "nearest", "dense").contains(mode))
            throw new IllegalArgumentException("Offline palette bridge supports the real MaterialPalette analysis modes materials/nearest/dense only.");
        JsonObject result = base(); result.add("result", MaterialPalette.load().query(arguments)); return result;
    }

    private JsonObject paletteRequests(JsonObject request) {
        if (!request.has("requests")) return palette(request.getAsJsonObject("arguments"));
        JsonObject result=base(); JsonArray responses=new JsonArray();
        for (var arguments : request.getAsJsonArray("requests")) {
            try { responses.add(palette(arguments.getAsJsonObject())); }
            catch (Exception error) { JsonObject rejected=base(); rejected.addProperty("ok",false); rejected.addProperty("error",error.getMessage()); responses.add(rejected); }
        }
        result.add("responses",responses); return result;
    }

    private JsonObject validateBatches(JsonObject request) {
        if (!request.has("batches")) return validateBatch(request);
        JsonObject result=base(); JsonArray batches=new JsonArray(); boolean valid=true;
        SandboxSession shared = fixture(request.has("context") ? request.getAsJsonObject("context") : new JsonObject());
        for (var element : request.getAsJsonArray("batches")) {
            JsonObject batch=element.getAsJsonObject().deepCopy();
            JsonObject validation=validateBatch(batch,batch.has("context")?fixture(batch.getAsJsonObject("context")):shared); batches.add(validation);
            valid &= validation.get("valid").getAsBoolean();
        }
        result.addProperty("valid",valid); result.add("batches",batches); return result;
    }

    private JsonObject validateBatch(JsonObject request) {
        return validateBatch(request,fixture(request.has("context") ? request.getAsJsonObject("context") : new JsonObject()));
    }

    private JsonObject validateBatch(JsonObject request, SandboxSession fixture) {
        JsonObject result = base(); JsonArray checks = new JsonArray();
        List<String> names = new ArrayList<>(); boolean valid = true;
        for (JsonElement element : request.getAsJsonArray("calls")) {
            JsonObject call = element.getAsJsonObject(), check = new JsonObject();
            String name = text(call, "name", ""); names.add(name); check.addProperty("name", name);
            try {
                AgentTool tool = tools.get(name);
                if (tool == null) throw new IllegalArgumentException("Unknown registered MineAgent tool: " + name);
                JsonObject arguments = call.has("arguments") ? call.getAsJsonObject("arguments") : new JsonObject();
                ordinarySchema(arguments, tool.inputSchema(), "arguments");
                if (AgentMeshTools.NAMES.contains(name)) {
                    AgentMeshTools.validateArguments(name, arguments);
                    check.add("geometry", geometry(name, arguments, fixture));
                } else {
                    validateCoordinates(arguments, fixture);
                    if (name.equals("mineagent_orthographic_capture")) OrthographicView.validateArguments(arguments);
                    if (name.equals("mineagent_set_anchor")) {
                        if (arguments.has("anchors")) for (JsonElement e : arguments.getAsJsonArray("anchors")) {
                            JsonObject anchor = e.getAsJsonObject();
                            fixture.setAnchor(anchor.get("name").getAsString(), pos(anchor.get("pos").getAsString(), fixture));
                        }
                        else fixture.setAnchor(arguments.get("name").getAsString(), pos(arguments.get("pos").getAsString(), fixture));
                    }
                    if (name.equals("mineagent_prototype_sandbox_create")) fixture.createPrototypeSandbox(pos(arguments.get("pos1").getAsString(),fixture),pos(arguments.get("pos2").getAsString(),fixture));
                    if (name.equals("mineagent_prototype_sandbox_clear")) fixture.clearPrototypeSandbox();
                    if (name.equals("mineagent_block_palette_query")) check.add("palette", palette(arguments).get("result"));
                    if (name.equals(PythonTools.EXECUTE)) {
                        JsonObject expanded=python(arguments,fixture); check.add("python",expanded);
                        if (!expanded.get("inner_arguments_valid").getAsBoolean()) throw new IllegalArgumentException("Python expanded plan contains invalid registered arguments; inspect python.expanded_validation");
                    }
                    if (name.equals(PythonTools.SNAPSHOT)) {
                        if (arguments.has("pos1")!=arguments.has("pos2")) throw new IllegalArgumentException("Snapshot requires both pos1 and pos2.");
                        if (arguments.has("pos1")) readBounds(arguments,fixture);
                        check.addProperty("world_snapshot_unverified",true);
                    }
                }
                check.addProperty("arguments_valid", true);
                check.addProperty("execution", "not_executed");
            } catch (Exception failure) {
                valid = false; check.addProperty("arguments_valid", false); check.addProperty("error", failure.getMessage());
            }
            checks.add(check);
        }
        String policy = McpBatchPolicy.validate(names, integer(request, "outstanding_operations", 0));
        result.addProperty("batch_policy_valid", policy == null);
        if (policy != null) result.addProperty("batch_policy_error", policy);
        result.addProperty("valid", valid && policy == null); result.add("calls", checks);
        return result;
    }

    private JsonObject geometry(String name, JsonObject arguments, SandboxSession fixture) throws Exception {
        JsonObject info = new JsonObject();
        if (arguments.has("model_file")) {
            info.addProperty("validation", "schema only; model_file is not opened in offline evaluation");
            info.addProperty("geometry_unverified", true); return info;
        }
        MeshData mesh;
        if (name.equals("mineagent_shape_generate")) {
            ShapeMeshes.ShapeData d = new ShapeMeshes.ShapeData();
            JsonObject p = arguments.has("parameters") ? arguments.getAsJsonObject("parameters") : new JsonObject();
            d.radius = decimal(p,"radius",d.radius); d.height = decimal(p,"height",d.height); d.exponent = decimal(p,"exponent",d.exponent);
            d.innerRadius = decimal(p,"inner_radius",d.innerRadius); d.baseSize = decimal(p,"base_size",d.baseSize);
            d.ringMajorR = decimal(p,"major_radius",d.ringMajorR); d.ringMinorR = decimal(p,"minor_radius",d.ringMinorR);
            d.coneTopR = decimal(p,"top_radius",d.coneTopR); d.coneBottomR = decimal(p,"bottom_radius",d.coneBottomR);
            d.segments = integer(p,"segments",d.segments); d.ringSegs = integer(p,"ring_segments",d.ringSegs);
            d.ringTubeSegs = integer(p,"tube_segments",d.ringTubeSegs); d.sides = integer(p,"sides",d.sides);
            mesh = ShapeMeshes.create(arguments.get("shape").getAsString(),d);
            if (arguments.has("pos1")) {
                BlockPos a = pos(arguments.get("pos1").getAsString(),fixture), b = pos(arguments.get("pos2").getAsString(),fixture);
                mesh = ShapeMeshes.inscribe(mesh,new Point(Math.min(a.getX(),b.getX()),Math.min(a.getY(),b.getY()),Math.min(a.getZ(),b.getZ())),
                    new Point(Math.max(a.getX(),b.getX())+1.0,Math.max(a.getY(),b.getY())+1.0,Math.max(a.getZ(),b.getZ())+1.0));
            }
        } else if (name.equals("mineagent_surface_generate")) {
            mesh = SurfaceMeshes.create(arguments.get("mode").getAsString(),points(arguments.getAsJsonArray("points")),
                integer(arguments,"rows",2),integer(arguments,"columns",2),integer(arguments,"subdivisions",8),
                decimal(arguments,"thickness",1),text(arguments,"thickness_axis","y"));
        } else {
            List<Point> vertices = points(arguments.getAsJsonArray("vertices")); List<Face> faces = new ArrayList<>();
            JsonArray colors = arguments.has("face_colors") ? arguments.getAsJsonArray("face_colors") : null;
            if (colors != null && colors.size() != arguments.getAsJsonArray("faces").size()) throw new IllegalArgumentException("face_colors must have one entry per triangle.");
            for (JsonElement e : arguments.getAsJsonArray("faces")) {
                JsonArray face = e.getAsJsonArray();
                faces.add(new Face(face.get(0).getAsInt(),face.get(1).getAsInt(),face.get(2).getAsInt(),colors==null?-1:rgb(colors.get(faces.size()).getAsString())));
            }
            mesh = new MeshData(vertices,faces);
        }
        BlockPos origin = pos(text(arguments,"origin","0,0,0"),fixture);
        Point anchor = new Point(origin.getX(),origin.getY(),origin.getZ()).add(point(arguments,"translation",new Point(0,0,0)));
        mesh = mesh.transform(anchor,point(arguments,"scale",new Point(1,1,1)),point(arguments,"rotation",new Point(0,0,0)));
        boolean refine = bool(arguments,"refine",false), preview = bool(arguments,"preview",false), colors = bool(arguments,"coloring",false);
        int resolution = integer(arguments,"resolution",16);
        if (resolution != 8 && resolution != 16 && resolution != 32) throw new IllegalArgumentException("resolution must be 8,16,32.");
        if (arguments.has("variants")) {
            var enabled = arguments.getAsJsonArray("variants"); Set<String> unique = new HashSet<>();
            for (JsonElement e : enabled) if (!unique.add(e.getAsString())) throw new IllegalArgumentException("Duplicate variant categories.");
        }
        Map<String,String> materialMap = new LinkedHashMap<>();
        if (arguments.has("materials")) for (var e : arguments.getAsJsonObject("materials").entrySet()) materialMap.put(e.getKey(),e.getValue().getAsString());
        if (refine) {
            List<String> enabled = new ArrayList<>();
            if (arguments.has("variants")) for (var e : arguments.getAsJsonArray("variants")) enabled.add(e.getAsString());
            else enabled.addAll(List.of("full","slab","stairs","wall"));
            info.addProperty("shape_candidates",MeshMaterials.templates(build,enabled,materialMap,resolution).size());
        } else MeshMaterials.parse(build,text(arguments,"block",materialMap.getOrDefault("full","minecraft:stone")));
        if (arguments.has("uniform_color")) rgb(arguments.get("uniform_color").getAsString());
        if (colors && !arguments.has("uniform_color") && mesh.faces().stream().noneMatch(f -> f.rgb() >= 0 || f.texture()!=null))
            throw new IllegalArgumentException("Coloring requires OBJ materials/textures, face_colors or uniform_color.");
        if (colors) {
            List<String> allowed = new ArrayList<>();
            if (arguments.has("allowed_blocks")) for (var e : arguments.getAsJsonArray("allowed_blocks")) allowed.add(e.getAsString());
            new MeshMaterials(decimal(arguments,"shape_weight",.8),allowed);
        }
        info.addProperty("vertices",mesh.vertices().size()); info.addProperty("triangles",mesh.faces().size());
        info.add("mesh_min", JSON.toJsonTree(mesh.min())); info.add("mesh_max",JSON.toJsonTree(mesh.max()));
        info.addProperty("validation", "pure mesh, material-state preparation and bounds; fitting and live side effects unverified");
        if (preview) { info.addProperty("preview_requested",true); return info; }
        mesh.requireClosed(); info.addProperty("closed_mesh_valid",true);
        BlockPos min = new BlockPos((int)Math.floor(mesh.min().x()),(int)Math.floor(mesh.min().y()),(int)Math.floor(mesh.min().z()));
        BlockPos max = new BlockPos(Math.max(min.getX(),(int)Math.ceil(mesh.max().x())-1),Math.max(min.getY(),(int)Math.ceil(mesh.max().y())-1),Math.max(min.getZ(),(int)Math.ceil(mesh.max().z())-1));
        long requested = EditRegionLimiter.Box.of(min,max).volume();
        int loX=Math.max(min.getX(),fixture.editMin().getX()),loY=Math.max(min.getY(),fixture.editMin().getY()),loZ=Math.max(min.getZ(),fixture.editMin().getZ());
        int hiX=Math.min(max.getX(),fixture.editMax().getX()),hiY=Math.min(max.getY(),fixture.editMax().getY()),hiZ=Math.min(max.getZ(),fixture.editMax().getZ());
        long clipped = loX>hiX||loY>hiY||loZ>hiZ ? 0 : EditRegionLimiter.Box.of(new BlockPos(loX,loY,loZ),new BlockPos(hiX,hiY,hiZ)).volume();
        EditRegionLimiter.requireBudget("offline geometry",clipped);
        long samples = Math.multiplyExact(clipped,refine?(long)resolution*resolution*resolution:1L);
        if (refine && samples>MeshFitter.MAX_SAMPLES) throw new IllegalArgumentException("Mesh fit exceeds " + MeshFitter.MAX_SAMPLES + " samples after fixture clipping.");
        info.addProperty("requested_bbox_cells",requested); info.addProperty("fixture_clipped_bbox_cells",clipped);
        info.addProperty("fixture_skipped_bbox_cells",requested-clipped); info.addProperty("estimated_samples",samples);
        return info;
    }

    private static SandboxSession fixture(JsonObject context) {
        SandboxSession fixture = new SandboxSession();
        JsonObject bounds = context.has("bounds") ? context.getAsJsonObject("bounds") : context.has("sandbox") ? context.getAsJsonObject("sandbox") : null;
        fixture.setBounds(bounds==null?new BlockPos(0,64,0):blockPoint(bounds.getAsJsonArray("min")),
            bounds==null?new BlockPos(63,111,63):blockPoint(bounds.getAsJsonArray("max")));
        if (context.has("anchors")) for (var e : context.getAsJsonObject("anchors").entrySet()) fixture.setAnchor(e.getKey(),blockPoint(e.getValue().getAsJsonArray()));
        if (context.has("prototype_sandbox")) {
            var prototype=context.getAsJsonObject("prototype_sandbox");
            fixture.createPrototypeSandbox(blockPoint(prototype.getAsJsonArray("min")),blockPoint(prototype.getAsJsonArray("max")));
        }
        return fixture;
    }

    private JsonObject python(JsonObject arguments,SandboxSession fixture) throws Exception {
        PythonTools.validateRequest(arguments);
        JsonObject request=arguments.deepCopy(), context=new JsonObject(), bounds=new JsonObject(), anchors=new JsonObject();
        bounds.add("min",array(fixture.editMin())); bounds.add("max",array(fixture.editMax())); context.add("bounds",bounds);
        fixture.anchors().forEach((name,position)->anchors.add(name,array(position))); context.add("anchors",anchors);
        JsonObject catalog=new JsonObject(), colors=new JsonObject(); JsonArray solid=new JsonArray();
        for (var block : BuiltInRegistries.BLOCK) {
            BlockState state=block.defaultBlockState(); JsonObject item=new JsonObject(),properties=new JsonObject(),defaults=new JsonObject();
            for (Property<?> property : state.getProperties()) {
                JsonArray values=new JsonArray(); for (var value : property.getPossibleValues()) values.add(valueName(property,value));
                properties.add(property.getName(),values); defaults.addProperty(property.getName(),stateValue(state,property));
            }
            item.add("properties",properties); item.add("defaults",defaults); item.add("tags",new JsonArray());
            catalog.add(BuiltInRegistries.BLOCK.getKey(block).toString(),item);
            if (state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE,BlockPos.ZERO)) solid.add(BlockStateParser.serialize(state));
        }
        for (var entry : BlockPaletteIndex.load().entries()) if (entry.hasColor()) { var c=entry.color(); colors.addProperty(entry.value("block_id"),(c.r()<<16)|(c.g()<<8)|c.b()); }
        context.add("catalog",catalog); context.add("colors",colors); context.add("solid_states",solid);
        context.add("world",new JsonObject()); context.add("heightmap",new JsonObject()); context.add("warnings",new JsonArray());
        JsonObject info=new JsonObject();
        if (arguments.has("read_bounds")) {
            BlockPos[] range=readBounds(arguments.getAsJsonObject("read_bounds"),fixture); JsonObject world=new JsonObject();
            for (int x=range[0].getX();x<=range[1].getX();x++) for (int y=range[0].getY();y<=range[1].getY();y++) for (int z=range[0].getZ();z<=range[1].getZ();z++) {
                JsonObject cell=new JsonObject();cell.addProperty("state","minecraft:air");cell.addProperty("light",15);cell.addProperty("block_light",0);cell.addProperty("sky_light",15);world.add(x+","+y+","+z,cell);
            }
            context.add("world",world);
            info.addProperty("read_fixture","synthetic air cells within declared read_bounds; no live world/light/chunk observations");
            info.addProperty("read_cells",world.size());
        }
        info.addProperty("context_provenance","offline declared bounds/anchors; production registered default-state catalog and bundled colors; empty tags/heightmap");
        request.add("context",context); JsonObject plan=PythonProcess.run(request);
        var expanded=PythonTools.expand(plan,tools,"offline",arguments.has("capture")?arguments.getAsJsonObject("capture"):null,bool(arguments,"preview",false));
        JsonObject nested=new JsonObject(); JsonArray calls=new JsonArray();
        for (AgentToolCall call : expanded) { JsonObject c=new JsonObject();c.addProperty("name",call.name());c.add("arguments",call.arguments());calls.add(c); }
        nested.add("calls",calls); JsonObject validation=validateBatch(nested,fixture);
        boolean innerValid=true; for (var e : validation.getAsJsonArray("calls")) innerValid &= e.getAsJsonObject().get("arguments_valid").getAsBoolean();
        if (!bool(arguments,"preview",false)) innerValid &= validation.get("batch_policy_valid").getAsBoolean();
        info.addProperty("inner_arguments_valid",innerValid);info.add("plan",plan);info.add("expanded_validation",validation);
        info.addProperty("execution","actual restricted plan-producing Python worker; expanded world tools/captures not executed");
        return info;
    }

    private static BlockPos[] readBounds(JsonObject args,SandboxSession fixture) throws Exception {
        BlockPos a=pos(args.get("pos1").getAsString(),fixture), b=pos(args.get("pos2").getAsString(),fixture);
        BlockPos min=new BlockPos(Math.min(a.getX(),b.getX()),Math.min(a.getY(),b.getY()),Math.min(a.getZ(),b.getZ()));
        BlockPos max=new BlockPos(Math.max(a.getX(),b.getX()),Math.max(a.getY(),b.getY()),Math.max(a.getZ(),b.getZ()));
        long dx=(long)max.getX()-min.getX()+1,dy=(long)max.getY()-min.getY()+1,dz=(long)max.getZ()-min.getZ()+1;
        if (dx>32768||dy>32768||dz>32768||dx*dy*dz>32768) throw new IllegalArgumentException("read_bounds is limited to 32768 cells.");
        if (min.getX()<EditRegionLimiter.MIN_WORLD_XZ||min.getZ()<EditRegionLimiter.MIN_WORLD_XZ||max.getX()>EditRegionLimiter.MAX_WORLD_XZ||max.getZ()>EditRegionLimiter.MAX_WORLD_XZ)
            throw new IllegalArgumentException("read_bounds must stay within Minecraft XZ world bounds.");
        return new BlockPos[]{min,max};
    }

    private static void validateCoordinates(JsonObject arguments, SandboxSession fixture) throws Exception {
        for (var e : arguments.entrySet()) {
            if (Set.of("pos","pos1","pos2","center","target","origin","from_reference","to_reference","reference").contains(e.getKey()) && e.getValue().isJsonPrimitive()) pos(e.getValue().getAsString(),fixture);
            if (e.getKey().equals("points") && e.getValue().isJsonArray()) for (var p : e.getValue().getAsJsonArray()) if (p.isJsonPrimitive()) pos(p.getAsString(),fixture);
            if (e.getKey().equals("blocks") && e.getValue().isJsonArray()) for (var p : e.getValue().getAsJsonArray()) pos(p.getAsJsonObject().get("pos").getAsString(),fixture);
        }
    }

    /** Schema validation for the exact exported schemas; no coercion from JSON numbers to strings. */
    private static void ordinarySchema(JsonElement value, JsonObject schema, String path) {
        if (value==null||value.isJsonNull()) throw new IllegalArgumentException(path+" cannot be null");
        String type = text(schema,"type","");
        switch (type) {
            case "object" -> {
                if (!value.isJsonObject()) throw new IllegalArgumentException(path+" must be an object");
                JsonObject object=value.getAsJsonObject(), properties=schema.getAsJsonObject("properties");
                if (schema.has("required")) for (JsonElement e : schema.getAsJsonArray("required")) if (!object.has(e.getAsString())) throw new IllegalArgumentException(path+" requires "+e.getAsString());
                for (var e : object.entrySet()) {
                    if (properties==null||!properties.has(e.getKey())) {
                        if (schema.has("additionalProperties")&&!schema.get("additionalProperties").getAsBoolean()) throw new IllegalArgumentException("Unknown field "+path+"."+e.getKey());
                    } else ordinarySchema(e.getValue(),properties.getAsJsonObject(e.getKey()),path+"."+e.getKey());
                }
            }
            case "array" -> {
                if (!value.isJsonArray()) throw new IllegalArgumentException(path+" must be an array");
                JsonArray a=value.getAsJsonArray();
                if (schema.has("minItems")&&a.size()<schema.get("minItems").getAsInt() || schema.has("maxItems")&&a.size()>schema.get("maxItems").getAsInt()) throw new IllegalArgumentException(path+" has an invalid length");
                if (schema.has("items")) for (JsonElement e : a) ordinarySchema(e,schema.getAsJsonObject("items"),path+"[]");
            }
            case "string" -> { if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(path+" must be a string"); }
            case "boolean" -> { if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException(path+" must be boolean"); }
            case "number", "integer" -> {
                if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(path+" must be numeric");
                double n=value.getAsDouble();
                if (!Double.isFinite(n)||type.equals("integer")&&n!=Math.rint(n)||schema.has("minimum")&&n<schema.get("minimum").getAsDouble()||schema.has("maximum")&&n>schema.get("maximum").getAsDouble()) throw new IllegalArgumentException(path+" is outside its supported range");
            }
            default -> { }
        }
        if (schema.has("enum")&&!schema.getAsJsonArray("enum").contains(value)) throw new IllegalArgumentException(path+" has an unsupported value");
    }

    private JsonObject selftest() throws Exception {
        int checks=0;
        if (tools.size()<30) throw new AssertionError("registry export too small"); checks++;
        if (palette(args("{\"mode\":\"nearest\",\"query\":\"#a3b4c5\",\"geometry_class\":\"cube\",\"limit\":\"4\"}")).getAsJsonObject("result").getAsJsonArray("matches").isEmpty()) throw new AssertionError("palette backend empty"); checks++;
        JsonObject valid=args("{\"calls\":[{\"name\":\"mineagent_shape_generate\",\"arguments\":{\"shape\":\"box\",\"pos1\":\"1,64,1\",\"pos2\":\"4,67,4\",\"block\":\"minecraft:stone\"}},{\"name\":\"mineagent_orthographic_capture\",\"arguments\":{\"target\":\"3,66,3\",\"yaw_degrees\":45,\"pitch_degrees\":35,\"view_height\":12,\"width\":512,\"height\":512}}]}");
        if (!validateBatch(valid).get("valid").getAsBoolean()) throw new AssertionError("valid geometry/capture fixture rejected"); checks++;
        JsonObject good=valid.deepCopy();
        valid.getAsJsonArray("calls").remove(1);
        if (validateBatch(valid).get("valid").getAsBoolean()) throw new AssertionError("capture debt accepted"); checks++;
        valid.getAsJsonArray("calls").get(0).getAsJsonObject().getAsJsonObject("arguments").addProperty("pos1","~,64,1");
        if (validateBatch(valid).getAsJsonArray("calls").get(0).getAsJsonObject().get("arguments_valid").getAsBoolean()) throw new AssertionError("relative coordinate accepted"); checks++;
        try { palette(args("{\"mode\":\"nearest\",\"query\":\"#a3b4c5\",\"limit\":4}")); throw new AssertionError("schema type mismatch accepted"); } catch (IllegalArgumentException expected) { checks++; }
        try { ordinarySchema(args("{\"shape\":\"box\",\"origin\":\"0,64,0\",\"invented\":1}"),tools.get("mineagent_shape_generate").inputSchema(),"arguments"); throw new AssertionError("unknown field accepted"); } catch (IllegalArgumentException expected) { checks++; }
        JsonObject budget=good.deepCopy(), shape=budget.getAsJsonArray("calls").get(0).getAsJsonObject().getAsJsonObject("arguments");
        shape.remove("block");shape.addProperty("refine",true);shape.addProperty("resolution",32);shape.addProperty("pos1","0,64,0");shape.addProperty("pos2","63,111,63");
        if (validateBatch(budget).get("valid").getAsBoolean()) throw new AssertionError("oversized refined sampling accepted");checks++;
        JsonObject prototype=good.deepCopy();
        prototype.add("context",args("{\"prototype_sandbox\":{\"min\":[1,64,1],\"max\":[2,65,2]}}"));
        long clipped=validateBatch(prototype).getAsJsonArray("calls").get(0).getAsJsonObject().getAsJsonObject("geometry").get("fixture_clipped_bbox_cells").getAsLong();
        if (clipped!=8) throw new AssertionError("prototype edit bounds ignored");checks++;
        JsonObject cross=args("{\"batches\":[{\"calls\":[{\"name\":\"mineagent_set_anchor\",\"arguments\":{\"anchors\":[{\"name\":\"base\",\"pos\":\"2,65,2\"}]}}]},{\"calls\":[{\"name\":\"mineagent_orthographic_capture\",\"arguments\":{\"target\":\"@base\",\"yaw_degrees\":45,\"pitch_degrees\":35,\"view_height\":12,\"width\":512,\"height\":512}}]}]}");
        if (!validateBatches(cross).get("valid").getAsBoolean()) throw new AssertionError("anchors lost between sequential batches");checks++;
        try { geometry("mineagent_surface_generate",args("{\"origin\":\"0,65,0\",\"mode\":\"bezier\",\"rows\":2,\"columns\":2,\"points\":[[0,0,0],[1,0,0],[0,0,1]]}"),fixture(new JsonObject())); throw new AssertionError("mismatched control net accepted"); } catch (IllegalArgumentException expected) {checks++;}
        try { geometry("mineagent_mesh_fit",args("{\"origin\":\"0,65,0\",\"vertices\":[[0,0,0],[1,0,0],[0,1,0]],\"faces\":[[0,1,2]]}"),fixture(new JsonObject())); throw new AssertionError("open inline mesh accepted"); } catch (IllegalArgumentException expected) {checks++;}
        JsonObject pythonArgs=args("{\"code\":\"mc.box((1,64,1),(2,65,2),block='minecraft:stone')\",\"capture\":{\"target\":\"2,65,2\",\"yaw_degrees\":45,\"pitch_degrees\":35,\"view_height\":12,\"width\":512,\"height\":512}}");
        if (!python(pythonArgs,fixture(new JsonObject())).get("inner_arguments_valid").getAsBoolean()) throw new AssertionError("valid Python native box expansion rejected");checks++;
        try { python(args("{\"code\":\"import os\",\"preview\":true}"),fixture(new JsonObject()));throw new AssertionError("unsafe Python import accepted"); } catch (IllegalArgumentException expected) {checks++;}
        try { PythonTools.validateRequest(args("{\"code\":\"def generate(x,y,z): return None\",\"mode\":\"per_block\"}"));throw new AssertionError("per_block without read bounds accepted"); } catch (IllegalArgumentException expected) {checks++;}
        try { readBounds(args("{\"pos1\":\"0,64,0\",\"pos2\":\"63,95,31\"}"),fixture(new JsonObject()));throw new AssertionError("oversized read accepted"); } catch (IllegalArgumentException expected) {checks++;}
        SandboxSession prototypeFixture=fixture(args("{\"prototype_sandbox\":{\"min\":[1,64,1],\"max\":[2,65,2]}}"));
        if (readBounds(args("{\"pos1\":\"0,64,0\",\"pos2\":\"3,67,3\"}"),prototypeFixture).length!=2) throw new AssertionError("read bounds falsely clipped to prototype");checks++;
        JsonObject result=base(); result.addProperty("checks",checks); result.addProperty("passed",true); return result;
    }

    private static JsonObject base() { JsonObject o=new JsonObject(); o.addProperty("ok",true); o.addProperty("scope",SCOPE); o.addProperty("world_executed",false); return o; }
    private static JsonObject args(String json) { return JsonParser.parseString(json).getAsJsonObject(); }
    private static String text(JsonObject o,String k,String fallback) { return o.has(k)?o.get(k).getAsString():fallback; }
    private static int integer(JsonObject o,String k,int fallback) { return o.has(k)?o.get(k).getAsInt():fallback; }
    private static double decimal(JsonObject o,String k,double fallback) { return o.has(k)?o.get(k).getAsDouble():fallback; }
    private static boolean bool(JsonObject o,String k,boolean fallback) { return o.has(k)?o.get(k).getAsBoolean():fallback; }
    private static BlockPos pos(String raw,SandboxSession fixture) throws Exception { return GeometryParameterParser.parseBlockPos(BlockPos.ZERO,fixture,raw).pos(); }
    private static BlockPos blockPoint(JsonArray a) { return new BlockPos(a.get(0).getAsInt(),a.get(1).getAsInt(),a.get(2).getAsInt()); }
    private static JsonArray array(BlockPos p) { JsonArray a=new JsonArray();a.add(p.getX());a.add(p.getY());a.add(p.getZ());return a; }
    @SuppressWarnings({"rawtypes","unchecked"}) private static String valueName(Property property,Comparable value) { return property.getName(value); }
    private static <T extends Comparable<T>> String stateValue(BlockState state,Property<T> property) { return property.getName(state.getValue(property)); }
    private static Point point(JsonObject o,String k,Point fallback) { return o.has(k)?points(singleton(o.get(k))).getFirst():fallback; }
    private static JsonArray singleton(JsonElement e) { JsonArray a=new JsonArray(); a.add(e); return a; }
    private static List<Point> points(JsonArray a) { List<Point> p=new ArrayList<>(); for (var e : a) { JsonArray v=e.getAsJsonArray(); p.add(new Point(v.get(0).getAsDouble(),v.get(1).getAsDouble(),v.get(2).getAsDouble())); } return p; }
    private static int rgb(String color) { if (!color.matches("#[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Color must be #RRGGBB"); return Integer.parseInt(color.substring(1),16); }
}
