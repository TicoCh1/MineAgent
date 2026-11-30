package com.tico.mineagent.agent.python;

import com.google.gson.*;
import com.tico.mineagent.agent.*;
import java.util.*;

/** Python is a plan-producing wrapper around registered tools, never a second edit backend. */
public final class PythonTools {
    public static final String EXECUTE="mineagent_python_execute", SNAPSHOT="mineagent_python_snapshot";
    private static final Set<String> EDITS=Set.of("mineagent_set_block","mineagent_shape_generate","mineagent_surface_generate","mineagent_mesh_fit","mineagent_line","mineagent_curve","mineagent_replace","mineagent_move","mineagent_copy","mineagent_paste","mineagent_stack","mineagent_rotate","mineagent_flip","mineagent_undo","mineagent_redo");
    public static List<AgentTool> tools() {
        JsonObject schema=JsonParser.parseString("""
            {"type":"object","additionalProperties":false,"required":["code"],"properties":{
              "code":{"type":"string","description":"Python 3.10+ source, at most 65536 characters. Prefer registered geometry/transform orchestration rather than voxel loops. Available: mc.box(pos1,pos2,block=...), mc.sphere(origin,radius,refine=True), mc.shape(shape,origin,**options), mc.surface, mc.mesh, mc.model_import, mc.line, mc.curve, mc.tool for transforms, mc.set_block for isolated/discrete edits; global MoreScript math/color/noise/block helpers and camelCase aliases. Use absolute tuples or @anchors, never ~. Imports limited to math/random; no files, network, packages, eval or private attributes."},
              "read_bounds":{"type":"object","additionalProperties":false,"required":["pos1","pos2"],"properties":{"pos1":{"type":"string"},"pos2":{"type":"string"}}},
              "mode":{"type":"string","enum":["once","per_block"],"description":"Default once. per_block is a bounded fallback for effects without a suitable native operator; calls generate(x,y,z) for every read_bounds cell, returning a state or None."},
              "preview":{"type":"boolean","description":"Return the validated plan without edits or captures; default false."},
              "seed":{"type":"integer","minimum":-2147483648,"maximum":2147483647},
              "points":{"type":"array","maxItems":256,"items":{"type":"array","minItems":3,"maxItems":3,"items":{"type":"number"}}},
              "modules":{"type":"array","maxItems":16,"items":{"type":"object","additionalProperties":false,"required":["name","code"],"properties":{"name":{"type":"string"},"code":{"type":"string"}}}}
            }}
            """).getAsJsonObject();
        schema.getAsJsonObject("properties").add("capture",com.tico.mineagent.capture.OrthographicView.inputSchema());
        JsonObject read=schema.getAsJsonObject("properties").getAsJsonObject("read_bounds").deepCopy();read.remove("required");
        return List.of(new AgentTool(EXECUTE,"Orchestrate native geometry and transforms with bounded Python parameters, functions and loops over parts; prefer those operators over per-cell rasterization of ordinary solids. Call this tool ALONE in an agent batch: its validated plan expands into at most 16 registered edit operations, with one synchronized orthographic capture after each 1-4 operations. For actual edits, supply capture with explicit target, yaw_degrees, pitch_degrees, view_height, width and height; no default sandbox framing or fixed view set is used. Sparse/discrete set_block calls coalesce into one bulk operation (65536 unique positions per script); this does not make voxel loops the preferred modelling representation. Code errors apply no edits; later execution failures can leave earlier operations applied, each separately undoable. Optional read_bounds supplies at most 32768 loaded world cells; reads outside it fail. Pure Python rewrites of MoreScript APIs; no Lua runtime. Call print(api_help()) or print(api_help(\"getFBMNoise\")) to discover signatures from Python. See docs/mcp-python-api.md for compatibility differences.",schema,false,(c,a)->{throw new IllegalStateException("Python requires AgentRuntime orchestration.");}),
            new AgentTool(SNAPSHOT,"Read Python planning context: block-state catalog, bundled palette, player/anchors/sandbox, and optionally at most 32768 loaded cells between pos1/pos2. Does not modify the world.",read,true,(c,a)->AgentToolOutput.ok(PythonSnapshot.capture(c,a))));
    }
    public static void validateRequest(JsonObject a) {
        validate(a,tools().getFirst().inputSchema(),"arguments");
        String code=a.get("code").getAsString();
        if(code.isBlank()||code.length()>PythonProcess.MAX_CODE)throw new IllegalArgumentException("code requires 1..65536 characters.");
        if(a.has("mode")&&a.get("mode").getAsString().equals("per_block")&&!a.has("read_bounds"))throw new IllegalArgumentException("per_block requires read_bounds.");
        int total=code.length();Set<String> names=new HashSet<>();
        if(a.has("modules"))for(var element:a.getAsJsonArray("modules")) {
            var item=element.getAsJsonObject();String name=item.get("name").getAsString();
            if(!name.matches("[A-Za-z][A-Za-z0-9_]{0,63}")||!names.add(name))throw new IllegalArgumentException("Module names must be unique simple identifiers.");
            total+=item.get("code").getAsString().length();
        }
        if(total>131072)throw new IllegalArgumentException("Total Python source is limited to 131072 characters.");
    }
    public static List<AgentToolCall> expand(JsonObject plan,Map<String,AgentTool> registry,String prefix,JsonObject capture,boolean preview) {
        JsonArray operations=plan.getAsJsonArray("operations");
        if(operations.size()>16)throw new IllegalArgumentException("Python plans allow at most 16 operations.");
        List<AgentToolCall> calls=new ArrayList<>();int count=0;
        for(var element:operations) {
            JsonObject op=element.getAsJsonObject();String name=op.get("name").getAsString();
            if(!EDITS.contains(name)||!registry.containsKey(name))throw new IllegalArgumentException("Python plan requests an unavailable edit tool: "+name);
            JsonObject args=op.getAsJsonObject("arguments");
            validate(args,registry.get(name).inputSchema(),"plan."+name);
            if(AgentMeshTools.NAMES.contains(name))AgentMeshTools.validateArguments(name,args);
            calls.add(new AgentToolCall(prefix+"-op-"+(++count),name,args));
            if(!preview && (count%4==0||count==operations.size())) {
                if(!registry.containsKey(MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL))throw new IllegalArgumentException("Python execution requires the orthographic capture tool.");
                if(capture==null)throw new IllegalArgumentException("Python edits require explicit capture parameters: target, yaw_degrees, pitch_degrees, view_height, width, height. Use preview=true to inspect the plan without capture.");
                com.tico.mineagent.capture.OrthographicView.validateArguments(capture);
                calls.add(new AgentToolCall(prefix+"-capture-"+count,MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL,capture.deepCopy()));
            }
        }
        return List.copyOf(calls);
    }
    private static void validate(JsonElement value,JsonObject schema,String path) {
        if(value==null||value.isJsonNull())throw new IllegalArgumentException(path+" must not be null.");
        String type=schema.get("type").getAsString();
        switch(type) {
            case "object" -> {
                if(!value.isJsonObject())throw new IllegalArgumentException(path+" must be an object.");
                var obj=value.getAsJsonObject();var props=schema.getAsJsonObject("properties");
                if(schema.has("required"))for(var key:schema.getAsJsonArray("required"))if(!obj.has(key.getAsString()))throw new IllegalArgumentException(path+" requires "+key.getAsString());
                for(var e:obj.entrySet()) { if(!props.has(e.getKey()))throw new IllegalArgumentException("Unknown field "+path+"."+e.getKey());validate(e.getValue(),props.getAsJsonObject(e.getKey()),path+"."+e.getKey()); }
            }
            case "array" -> {
                if(!value.isJsonArray())throw new IllegalArgumentException(path+" must be an array.");
                var array=value.getAsJsonArray();
                if((schema.has("minItems")&&array.size()<schema.get("minItems").getAsInt())||(schema.has("maxItems")&&array.size()>schema.get("maxItems").getAsInt()))throw new IllegalArgumentException(path+" has invalid length.");
                for(var item:array)validate(item,schema.getAsJsonObject("items"),path+"[]");
            }
            case "string" -> {if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isString()||value.getAsString().length()>65536)throw new IllegalArgumentException(path+" must be a string of at most 65536 characters.");}
            case "boolean" -> {if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean())throw new IllegalArgumentException(path+" must be boolean.");}
            case "number","integer" -> {
                if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException(path+" must be numeric.");double n=value.getAsDouble();
                if(!Double.isFinite(n)||(type.equals("integer")&&n!=Math.rint(n))||(schema.has("minimum")&&n<schema.get("minimum").getAsDouble())||(schema.has("maximum")&&n>schema.get("maximum").getAsDouble()))throw new IllegalArgumentException(path+" is outside its numeric range.");
            }
            default -> throw new IllegalArgumentException("Unsupported schema type: "+type);
        }
        if(schema.has("enum")&&!schema.getAsJsonArray("enum").contains(value))throw new IllegalArgumentException(path+" has an unsupported value.");
    }
    private PythonTools() {}
}
