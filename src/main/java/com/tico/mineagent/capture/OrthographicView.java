package com.tico.mineagent.capture;

import net.minecraft.world.phys.Vec3;

/** One freely positioned parallel/axonometric view; no selection or bbox framing. */
public final class OrthographicView {
    private OrthographicView() {}
    public static com.google.gson.JsonObject inputSchema() {
        return com.google.gson.JsonParser.parseString("""
            {"type":"object","additionalProperties":false,
             "required":["target","yaw_degrees","pitch_degrees","view_height","width","height"],
             "properties":{
               "target":{"type":"string","description":"Look-at target block coordinate x,y,z or @anchor+dx,dy,dz; never ~. The target block center is the image center."},
               "yaw_degrees":{"type":"number","description":"Minecraft view azimuth: 0 looks +Z, 90 looks -X, 180 looks -Z, 270 looks +X."},
               "pitch_degrees":{"type":"number","minimum":-90,"maximum":90,"description":"View elevation: positive looks downward. Use any angle; 35.264 is a common axonometric angle."},
               "view_height":{"type":"number","minimum":0.25,"maximum":4096,"description":"Vertical size of the parallel view in world blocks. Horizontal size follows the pixel aspect ratio; independent of sandbox and distance."},
               "width":{"type":"integer","minimum":256,"maximum":1920,"description":"Output image width in pixels."},
               "height":{"type":"integer","minimum":256,"maximum":1080,"description":"Output image height in pixels."}
             }}
            """).getAsJsonObject();
    }
    public static void validateArguments(com.google.gson.JsonObject args) {
        var props = inputSchema().getAsJsonObject("properties");
        for (String key : props.keySet()) {
            if (!args.has(key) || !args.get(key).isJsonPrimitive()) throw new IllegalArgumentException("Orthographic capture requires " + key + ".");
            var value = args.getAsJsonPrimitive(key);
            if (key.equals("target")) {
                if (!value.isString() || value.getAsString().isBlank() || value.getAsString().contains("~"))
                    throw new IllegalArgumentException("target requires an absolute coordinate or named anchor, never ~.");
                continue;
            }
            if (!value.isNumber() || !Double.isFinite(value.getAsDouble())) throw new IllegalArgumentException(key + " must be finite and numeric.");
            double n = value.getAsDouble(); var spec = props.getAsJsonObject(key);
            if ((spec.has("minimum") && n < spec.get("minimum").getAsDouble())
                    || (spec.has("maximum") && n > spec.get("maximum").getAsDouble())
                    || (spec.get("type").getAsString().equals("integer") && n != Math.rint(n)))
                throw new IllegalArgumentException(key + " is outside its supported range.");
        }
        for (String key : args.keySet()) if (!props.has(key)) throw new IllegalArgumentException("Unknown orthographic capture argument: " + key);
    }
    public static void validateHeight(double height) {
        if (!Double.isFinite(height) || height < 0.25 || height > 4096)
            throw new IllegalArgumentException("view_height must be between 0.25 and 4096 world blocks.");
    }
    public static Vec3 cameraPosition(Vec3 target, double yawDegrees, double pitchDegrees, double height) {
        validateHeight(height);
        if (!Double.isFinite(target.x) || !Double.isFinite(target.y) || !Double.isFinite(target.z)
                || !Double.isFinite(yawDegrees) || !Double.isFinite(pitchDegrees) || Math.abs(pitchDegrees) > 90)
            throw new IllegalArgumentException("Orthographic target/angles must be finite; pitch must be within -90..90.");
        double yaw = Math.toRadians(yawDegrees), pitch = Math.toRadians(pitchDegrees);
        Vec3 forward = new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        return target.subtract(forward.scale(height + 32));
    }
}
