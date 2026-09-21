package com.tico.mineagent.capture;

import com.google.gson.JsonObject;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.geometry.GeometryParameterParser;
import com.tico.mineagent.sandbox.SandboxSessions;
import net.minecraft.server.level.ServerPlayer;

/** Resolve anchors on the server before sending a bounded, absolute capture request to the client. */
public final class CaptureRequests {
    private CaptureRequests() {}
    public static JsonObject options(ServerPlayer player,JsonObject args,boolean section,boolean forceDepth) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        JsonObject options=CaptureChannels.options(args,forceDepth);
        if(section) {
            CaptureChannels.validateCamera(args,true);
            var sandbox=SandboxSessions.get(player);
            var a=GeometryParameterParser.parseBlockPos(player.blockPosition(),sandbox,args.get("region_pos1").getAsString()).pos();
            var b=GeometryParameterParser.parseBlockPos(player.blockPosition(),sandbox,args.get("region_pos2").getAsString()).pos();
            CaptureChannels.validateRegion(a,b);
            var box=EditRegionLimiter.Box.of(a,b);
            if(box.min().getY()<player.level().getMinY() || box.max().getY()>=player.level().getMaxY()) throw new IllegalArgumentException("Section region exceeds world height.");
            JsonObject s=new JsonObject();s.add("min",CaptureChannels.blockJson(box.min()));s.add("max",CaptureChannels.blockJson(box.max()));
            for(String key:new String[]{"plane_point","plane_normal","keep_side","cap"}) s.add(key,args.get(key).deepCopy());
            options.add("section",s);
        }
        return options;
    }
}
