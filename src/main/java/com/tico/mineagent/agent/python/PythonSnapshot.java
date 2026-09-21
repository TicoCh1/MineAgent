package com.tico.mineagent.agent.python;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.tico.mineagent.agent.AgentToolContext;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.geometry.GeometryParameterParser;
import com.tico.mineagent.palette.BlockPaletteIndex;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import java.util.ArrayList;
import java.util.List;

/** Server-thread, registered read path for a bounded Python planning snapshot. */
public final class PythonSnapshot {
    public static JsonObject capture(AgentToolContext context, JsonObject args) throws Exception {
        var level=(ServerLevel)context.player().level();
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Python snapshots require server dispatch.");
        if (!context.sandbox().canEdit()) throw new IllegalStateException("Select a complete sandbox first.");
        for (String key:args.keySet()) if (!List.of("pos1","pos2").contains(key)) throw new IllegalArgumentException("Unknown snapshot argument: "+key);
        if (args.has("pos1")!=args.has("pos2")) throw new IllegalArgumentException("Snapshot requires both pos1 and pos2.");
        JsonObject out=new JsonObject(),bounds=new JsonObject(),anchors=new JsonObject();
        bounds.addProperty("unrestricted",context.sandbox().isFullAccess());
        if (!context.sandbox().isFullAccess()) { bounds.add("min",pos(context.sandbox().editMin())); bounds.add("max",pos(context.sandbox().editMax())); }
        out.add("bounds",bounds);
        context.sandbox().anchors().forEach((name,p)->anchors.add(name,pos(p)));out.add("anchors",anchors);
        JsonObject player=new JsonObject();
        player.addProperty("player_x",context.player().getX());player.addProperty("player_y",context.player().getY());player.addProperty("player_z",context.player().getZ());
        player.addProperty("player_yaw",context.player().getYRot());player.addProperty("player_pitch",context.player().getXRot());out.add("player",player);
        String active="minecraft:stone";
        if(context.player().getMainHandItem().getItem() instanceof net.minecraft.world.item.BlockItem item) active=BlockStateParser.serialize(item.getBlock().defaultBlockState());
        out.addProperty("active_block_state",active);
        JsonObject catalog=new JsonObject();JsonArray solid=new JsonArray();
        for(var block:BuiltInRegistries.BLOCK) {
            BlockState state=block.defaultBlockState();JsonObject entry=new JsonObject(),properties=new JsonObject(),defaults=new JsonObject();
            for(Property<?> property:state.getProperties()) {
                JsonArray values=new JsonArray();for(var value:property.getPossibleValues()) values.add(valueName(property,value));
                properties.add(property.getName(),values);defaults.addProperty(property.getName(),stateValue(state,property));
            }
            entry.add("properties",properties);entry.add("defaults",defaults);JsonArray tags=new JsonArray();state.getTags().forEach(tag->tags.add(tag.location().toString()));entry.add("tags",tags);
            catalog.add(BuiltInRegistries.BLOCK.getKey(block).toString(),entry);
            for(BlockState variant:block.getStateDefinition().getPossibleStates())
                if(variant.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE,BlockPos.ZERO)) solid.add(BlockStateParser.serialize(variant));
        }
        out.add("catalog",catalog);out.add("solid_states",solid);
        JsonObject colors=new JsonObject();
        for(var entry:BlockPaletteIndex.load().entries()) if(entry.hasColor()) {
            var c=entry.color();colors.addProperty(entry.value("block_id"),(c.r()<<16)|(c.g()<<8)|c.b());
        }
        out.add("colors",colors);
        JsonObject world=new JsonObject(),heightmap=new JsonObject();List<String>warnings=new ArrayList<>();
        if(args.has("pos1")) {
            var a=GeometryParameterParser.parseBlockPos(context.player().blockPosition(),context.sandbox(),args.get("pos1").getAsString());
            var b=GeometryParameterParser.parseBlockPos(context.player().blockPosition(),context.sandbox(),args.get("pos2").getAsString());
            warnings.addAll(a.warnings());warnings.addAll(b.warnings());
            BlockPos min=new BlockPos(Math.min(a.pos().getX(),b.pos().getX()),Math.min(a.pos().getY(),b.pos().getY()),Math.min(a.pos().getZ(),b.pos().getZ()));
            BlockPos max=new BlockPos(Math.max(a.pos().getX(),b.pos().getX()),Math.max(a.pos().getY(),b.pos().getY()),Math.max(a.pos().getZ(),b.pos().getZ()));
            long dx=(long)max.getX()-min.getX()+1,dy=(long)max.getY()-min.getY()+1,dz=(long)max.getZ()-min.getZ()+1;
            if(dx>32768||dy>32768||dz>32768)throw new IllegalArgumentException("read_bounds is limited to 32768 cells.");
            long count=dx*dy*dz;
            if(count<=0||count>32768)throw new IllegalArgumentException("read_bounds is limited to 32768 cells; split larger reads.");
            if(!EditRegionLimiter.insideWorld(level,min)||!EditRegionLimiter.insideWorld(level,max))throw new IllegalArgumentException("read_bounds must stay within Minecraft world bounds.");
            for(int x=min.getX();x<=max.getX();x++)for(int z=min.getZ();z<=max.getZ();z++) {
                if(!level.hasChunkAt(new BlockPos(x,min.getY(),z)))throw new IllegalArgumentException("read_bounds includes unloaded chunks; load the area first.");
                heightmap.addProperty(x+","+z,level.getHeight(Heightmap.Types.MOTION_BLOCKING,x,z));
                for(int y=min.getY();y<=max.getY();y++) {
                    BlockPos p=new BlockPos(x,y,z);JsonObject cell=new JsonObject();cell.addProperty("state",BlockStateParser.serialize(level.getBlockState(p)));
                    cell.addProperty("block_light",level.getBrightness(LightLayer.BLOCK,p));cell.addProperty("sky_light",level.getBrightness(LightLayer.SKY,p));cell.addProperty("light",level.getMaxLocalRawBrightness(p));
                    world.add(x+","+y+","+z,cell);
                }
            }
        }
        out.add("world",world);out.add("heightmap",heightmap);JsonArray warningJson=new JsonArray();warnings.forEach(warningJson::add);out.add("warnings",warningJson);
        out.addProperty("read_cells",world.size());out.addProperty("palette_source",BlockPaletteIndex.resourcePath());
        return out;
    }
    @SuppressWarnings({"unchecked","rawtypes"}) private static String valueName(Property p,Comparable v) { return p.getName(v); }
    private static <T extends Comparable<T>> String stateValue(BlockState s,Property<T> p) { return p.getName(s.getValue(p)); }
    private static JsonArray pos(BlockPos p) { JsonArray a=new JsonArray();a.add(p.getX());a.add(p.getY());a.add(p.getZ());return a; }
    private PythonSnapshot() {}
}
