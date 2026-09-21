package com.tico.mineagent.capture;

import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import com.tico.mineagent.geometry.EditRegionLimiter;
import java.util.Set;

/** Shared wire/schema validation. A section region is a read budget, never camera framing. */
public final class CaptureChannels {
    public static final int MAX_SECTION_BLOCKS = 32768;
    private CaptureChannels() {}

    public static JsonObject cameraSchema(boolean section) {
        JsonObject schema = OrthographicView.inputSchema();
        addDepthProperties(schema);
        if (section) {
            JsonObject props = schema.getAsJsonObject("properties");
            props.add("region_pos1", string("First inclusive read-region block coordinate, absolute or named anchor."));
            props.add("region_pos2", string("Second inclusive read-region block coordinate. At most 32768 blocks, each axis at most 128."));
            props.add("plane_point", vector("Exact world-space XYZ point on the cutting plane; fractional coordinates allowed."));
            props.add("plane_normal", vector("Nonzero plane normal. Independent of camera yaw/pitch."));
            props.add("keep_side", JsonParser.parseString("{\"type\":\"string\",\"enum\":[\"positive\",\"negative\"],\"description\":\"Retained side of dot(position-plane_point, plane_normal).\"}"));
            props.add("cap", JsonParser.parseString("{\"type\":\"boolean\",\"description\":\"Fill closed model cross-sections with a contrasting solid cut surface. Open models are reported.\"}"));
            for (String key : java.util.List.of("region_pos1", "region_pos2", "plane_point", "plane_normal", "keep_side", "cap")) schema.getAsJsonArray("required").add(key);
        }
        return schema;
    }

    public static void addDepthProperties(JsonObject schema) {
        JsonObject props = schema.getAsJsonObject("properties");
        props.add("include_depth", JsonParser.parseString("{\"type\":\"boolean\",\"description\":\"Also save an aligned GPU depth PNG and metric float PFM with camera metadata; default false.\"}"));
        props.add("depth_near", JsonParser.parseString("{\"type\":\"number\",\"minimum\":0,\"description\":\"Near end of fixed depth preview range in view-axis blocks; default 0.\"}"));
        props.add("depth_far", JsonParser.parseString("{\"type\":\"number\",\"exclusiveMinimum\":0,\"maximum\":65536,\"description\":\"Far end of fixed preview range; default 256. Raw metric depth is never clamped to this range.\"}"));
    }

    public static JsonObject options(JsonObject args, boolean forceDepth) {
        JsonObject out = new JsonObject();
        if (args.has("include_depth") && (!args.get("include_depth").isJsonPrimitive() || !args.getAsJsonPrimitive("include_depth").isBoolean())) throw new IllegalArgumentException("include_depth must be boolean.");
        out.addProperty("include_depth", forceDepth || (args.has("include_depth") && args.get("include_depth").getAsBoolean()));
        out.addProperty("depth_near", number(args, "depth_near", 0));
        out.addProperty("depth_far", number(args, "depth_far", 256));
        validateOptions(out);
        return out;
    }

    public static void validateCamera(JsonObject args, boolean section) {
        JsonObject camera = args.deepCopy();
        for (String key : cameraSchema(section).getAsJsonObject("properties").keySet())
            if (!OrthographicView.inputSchema().getAsJsonObject("properties").has(key)) camera.remove(key);
        OrthographicView.validateArguments(camera);
        options(args, false);
        for (String key : args.keySet()) if (!cameraSchema(section).getAsJsonObject("properties").has(key)) throw new IllegalArgumentException("Unknown capture argument: " + key);
        if (section) {
            for (String key : new String[]{"region_pos1", "region_pos2"}) {
                if (!args.has(key) || !args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isString() || args.get(key).getAsString().isBlank() || args.get(key).getAsString().contains("~")) throw new IllegalArgumentException(key + " requires absolute or named-anchor coordinates, never ~.");
            }
            readVector(args, "plane_point");
            Vec3 normal = readVector(args, "plane_normal");
            if (normal.lengthSqr() < 1e-16 || !Double.isFinite(normal.lengthSqr())) throw new IllegalArgumentException("plane_normal must have a finite nonzero length.");
            if (!args.has("keep_side") || !args.get("keep_side").isJsonPrimitive() || !args.getAsJsonPrimitive("keep_side").isString() || !Set.of("positive", "negative").contains(args.get("keep_side").getAsString())) throw new IllegalArgumentException("keep_side must be positive or negative.");
            if (!args.has("cap") || !args.get("cap").isJsonPrimitive() || !args.getAsJsonPrimitive("cap").isBoolean()) throw new IllegalArgumentException("cap must be boolean.");
        }
    }

    public static void validateOptions(JsonObject options) {
        if (options.has("include_depth") && (!options.get("include_depth").isJsonPrimitive() || !options.getAsJsonPrimitive("include_depth").isBoolean())) throw new IllegalArgumentException("include_depth must be boolean.");
        for (String key:options.keySet()) if (!Set.of("include_depth","depth_near","depth_far","section").contains(key)) throw new IllegalArgumentException("Unknown capture option: "+key);
        double near = number(options, "depth_near", 0), far = number(options, "depth_far", 256);
        if (near < 0 || far <= near || far > 65536) throw new IllegalArgumentException("Depth preview requires 0 <= depth_near < depth_far <= 65536.");
        if (options.has("section")) {
            JsonObject s = options.getAsJsonObject("section");
            var min=blockVector(s,"min"); var max=blockVector(s,"max");
            validateRegion(min,max);
            if(min.getX()>max.getX() || min.getY()>max.getY() || min.getZ()>max.getZ()) throw new IllegalArgumentException("Section wire bounds must be normalized.");
            if(!s.has("keep_side") || !s.get("keep_side").isJsonPrimitive() || !s.getAsJsonPrimitive("keep_side").isString() || !Set.of("positive","negative").contains(s.get("keep_side").getAsString())) throw new IllegalArgumentException("Invalid section keep_side.");
            if(!s.has("cap") || !s.get("cap").isJsonPrimitive() || !s.getAsJsonPrimitive("cap").isBoolean()) throw new IllegalArgumentException("Section cap must be boolean.");
            readVector(s, "plane_point");
            Vec3 normal = readVector(s, "plane_normal");
            if (normal.lengthSqr() < 1e-16 || !Double.isFinite(normal.lengthSqr())) throw new IllegalArgumentException("Invalid section normal.");
        }
    }

    public static void validateRegion(BlockPos a, BlockPos b) {
        var box = EditRegionLimiter.Box.of(a, b);
        if (box.volume() > MAX_SECTION_BLOCKS || (long)box.max().getX()-box.min().getX()+1 > 128 || (long)box.max().getY()-box.min().getY()+1 > 128 || (long)box.max().getZ()-box.min().getZ()+1 > 128)
            throw new IllegalArgumentException("Section read region is limited to 32768 blocks and 128 blocks per axis.");
        for (BlockPos p : new BlockPos[]{a,b}) if (p.getX() < EditRegionLimiter.MIN_WORLD_XZ || p.getX() > EditRegionLimiter.MAX_WORLD_XZ || p.getZ() < EditRegionLimiter.MIN_WORLD_XZ || p.getZ() > EditRegionLimiter.MAX_WORLD_XZ) throw new IllegalArgumentException("Section region exceeds world X/Z limits.");
    }

    public static double number(JsonObject args, String key, double fallback) {
        if (!args.has(key)) return fallback;
        if (!args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isNumber() || !Double.isFinite(args.get(key).getAsDouble())) throw new IllegalArgumentException(key + " must be finite and numeric.");
        return args.get(key).getAsDouble();
    }
    public static Vec3 readVector(JsonObject args, String key) {
        if (!args.has(key) || !args.get(key).isJsonArray() || args.getAsJsonArray(key).size() != 3) throw new IllegalArgumentException(key + " requires three finite numbers.");
        JsonArray a = args.getAsJsonArray(key);
        for (JsonElement e : a) if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || !Double.isFinite(e.getAsDouble())) throw new IllegalArgumentException(key + " requires three finite numbers.");
        return new Vec3(a.get(0).getAsDouble(),a.get(1).getAsDouble(),a.get(2).getAsDouble());
    }
    public static BlockPos blockVector(JsonObject args, String key) {
        Vec3 v = readVector(args,key);
        for (double d : new double[]{v.x,v.y,v.z}) if (d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) throw new IllegalArgumentException(key + " requires integer block coordinates.");
        return new BlockPos((int)v.x,(int)v.y,(int)v.z);
    }
    public static JsonArray vectorJson(Vec3 v) { JsonArray a = new JsonArray(); a.add(v.x);a.add(v.y);a.add(v.z);return a; }
    public static JsonArray blockJson(BlockPos p) { return vectorJson(new Vec3(p.getX(),p.getY(),p.getZ())); }
    private static JsonObject string(String description) { JsonObject s=new JsonObject();s.addProperty("type","string");s.addProperty("description",description);return s; }
    private static JsonObject vector(String description) { JsonObject s=JsonParser.parseString("{\"type\":\"array\",\"minItems\":3,\"maxItems\":3,\"items\":{\"type\":\"number\"}}").getAsJsonObject();s.addProperty("description",description);return s; }
}
