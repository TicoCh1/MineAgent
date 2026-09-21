package com.tico.mineagent.geometry.mesh;

import com.mojang.brigadier.StringReader;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import com.tico.mineagent.palette.BlockPaletteIndex;
import com.tico.mineagent.palette.Oklab;

/** MoreScript VoxelBlockStates/TextureColorResolver adapted to Mojang mappings and the
 * bundled MineAgent catalog. Copyright (c) 2026 Tang; GPL-3.0-or-later.
 * Modified 2026-09-05: use actual outline geometry, no Axiom or client color-map dependency.
 */
public final class MeshMaterials {
    public static final List<String> TYPES=List.of("full","slab","stairs","trapdoor","piston","wall","pane","daylight_detector");
    private static final String[] DEFAULTS={"stone","stone_slab","stone_stairs","iron_trapdoor","piston","andesite_wall","light_gray_stained_glass_pane","daylight_detector"};
    public record Template(String type,BlockState state,MeshFitter.Candidate mask) {}
    private record Colored(BlockState state,String type,Oklab color) {}
    public static List<Template> templates(CommandBuildContext registry,List<String> enabled,Map<String,String> materials,int resolution) throws Exception {
        for(String key:enabled)if(!TYPES.contains(key))throw new IllegalArgumentException("Unknown variant category: "+key);
        List<Template> result=new ArrayList<>();
        for(String type:enabled) {
            String base=materials.getOrDefault(type,"minecraft:"+DEFAULTS[TYPES.indexOf(type)]);
            if(base.contains("[")||base.contains("{"))throw new IllegalArgumentException("materials values must be bare block IDs; orientation is chosen by fitting.");
            if(!type(parse(registry,base)).equals(type))throw new IllegalArgumentException("Material "+base+" is not a "+type+" shape.");
            for(String props:properties(type)) {
                BlockState state=parse(registry,base+(props.isEmpty()?"":"["+props+"]"));
                var boxes=state.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).toAabbs();
                BitSet mask=new BitSet(resolution*resolution*resolution);int index=0;
                for(int x=0;x<resolution;x++)for(int y=0;y<resolution;y++)for(int z=0;z<resolution;z++,index++) {
                    double px=(x+.5)/resolution,py=(y+.5)/resolution,pz=(z+.5)/resolution;
                    for(var box:boxes)if(px>=box.minX&&px<box.maxX&&py>=box.minY&&py<box.maxY&&pz>=box.minZ&&pz<box.maxZ){mask.set(index);break;}
                }
                if(!mask.isEmpty()) result.add(new Template(type,state,new MeshFitter.Candidate(base+":"+props,mask)));
            }
        }
        return List.copyOf(result);
    }
    public static List<String> properties(String type) {
        List<String> out=new ArrayList<>();
        switch(type) {
            case "full" -> out.add("");
            case "slab" -> {out.add("type=bottom");out.add("type=top");}
            case "stairs" -> {for(String half:List.of("bottom","top"))for(String shape:List.of("straight","inner_left","outer_left"))for(String facing:List.of("north","south","east","west"))out.add("half="+half+",shape="+shape+",facing="+facing);}
            case "trapdoor" -> {out.add("open=false,half=bottom");out.add("open=false,half=top");for(String d:List.of("east","west","north","south"))out.add("open=true,half=bottom,facing="+d);}
            case "piston" -> {for(String d:List.of("up","down","east","west","north","south"))out.add("extended=true,facing="+d);}
            case "wall","pane" -> {for(int mask=0;mask<15;mask++){List<String> p=new ArrayList<>();int bit=0;for(String d:List.of("east","west","north","south")){boolean on=(mask&(1<<bit++))!=0;p.add(d+"="+(type.equals("wall")?(on?"tall":"none"):Boolean.toString(on)));}if(type.equals("wall"))p.add("up=false");out.add(String.join(",",p));}}
            case "daylight_detector" -> out.add("inverted=true,power=0");
            default -> throw new IllegalArgumentException("Unknown variant type: "+type);
        }
        return out;
    }
    public static BlockState parse(CommandBuildContext registry,String text) throws Exception {
        if(text.contains("{")||text.contains("~"))throw new IllegalArgumentException("NBT and player-relative syntax are not supported in mesh materials.");
        StringReader reader=new StringReader(text);BlockState s=BlockStateArgument.block(registry).parse(reader).getState();
        if(reader.canRead())throw new IllegalArgumentException("Trailing material input.");return s;
    }
    private static String type(BlockState state) {
        Block b=state.getBlock();
        if(b instanceof SlabBlock)return "slab";if(b instanceof StairBlock)return "stairs";if(b instanceof TrapDoorBlock)return "trapdoor";
        if(b instanceof PistonBaseBlock)return "piston";if(b instanceof WallBlock)return "wall";if(b instanceof IronBarsBlock)return "pane";
        if(b instanceof DaylightDetectorBlock)return "daylight_detector";
        var boxes=state.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).toAabbs();
        if(!state.hasBlockEntity()&&!state.isAir()&&boxes.size()==1){var a=boxes.getFirst();if(a.minX==0&&a.minY==0&&a.minZ==0&&a.maxX==1&&a.maxY==1&&a.maxZ==1)return "full";}
        return "unsupported";
    }
    private final List<Colored> palette=new ArrayList<>();
    private final Map<String,BlockState> cache=new HashMap<>();
    private final double shapeWeight;
    private final boolean restricted;
    public MeshMaterials(double shapeWeight,List<String> allowed) throws Exception {
        if(!Double.isFinite(shapeWeight)||shapeWeight<0||shapeWeight>1)throw new IllegalArgumentException("shape_weight must be 0..1.");this.shapeWeight=shapeWeight;this.restricted=!allowed.isEmpty();
        for(var entry:BlockPaletteIndex.load().entries()) {
            if(!entry.hasColor()||(!allowed.isEmpty()&&!allowed.contains(entry.value("block_id"))))continue;
            var id=ResourceLocation.tryParse(entry.value("block_id"));if(id==null||!BuiltInRegistries.BLOCK.containsKey(id))continue;
            BlockState state=BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();String t=type(state);
            if(state.hasBlockEntity()||t.equals("unsupported")||(!state.canOcclude()&&t.equals("full")))continue;
            var c=entry.color();palette.add(new Colored(state,t,Oklab.of((c.r()<<16)|(c.g()<<8)|c.b())));
        }
        if(palette.isEmpty())throw new IllegalArgumentException("No eligible colored materials in the bundled palette for allowed_blocks.");
    }
    public BlockState color(Template template,MeshFitter.Cell cell) {
        if(cell.rgb()<0)return template.state;
        String key=template.mask.key()+":"+cell.rgb()+":"+(int)(cell.fill()*100);BlockState old=cache.get(key);if(old!=null)return old;
        Oklab target=Oklab.of(cell.rgb());Colored full=null,variant=null;double fd=Double.MAX_VALUE,vd=Double.MAX_VALUE;
        for(Colored c:palette){double d=c.color.distance(target);if(c.type.equals("full")&&d<fd){full=c;fd=d;}if(c.type.equals(template.type)&&d<vd){variant=c;vd=d;}}
        if(restricted&&variant==null&&full==null)throw new IllegalArgumentException("allowed_blocks has no matching shape or full-block fallback for "+template.type);
        BlockState out=variant==null?template.state:copyProperties(template.state,variant.state);
        double variantScore=shapeWeight+(1-shapeWeight)*(variant==null?0:Math.max(0,1-vd/.35));
        double fullScore=shapeWeight*cell.fill()+(1-shapeWeight)*Math.max(0,1-fd/.35);
        if(full!=null&&(template.type.equals("full")||fullScore>variantScore||(restricted&&variant==null)))out=full.state;
        cache.put(key,out);return out;
    }
    private static BlockState copyProperties(BlockState from,BlockState to){for(Property<?> p:from.getProperties())if(to.hasProperty(p))to=copy(from,to,p);return to;}
    private static <T extends Comparable<T>> BlockState copy(BlockState from,BlockState to,Property<T> p){return to.setValue(p,from.getValue(p));}
}
