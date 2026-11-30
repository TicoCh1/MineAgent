package com.tico.mineagent;

import com.google.gson.*;
import com.tico.mineagent.palette.*;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Pure server-safe palette checks: no world, provider, display, or browser. */
final class PaletteRegressionTests {
    private static int checks;
    private static final Gson GSON=new Gson();
    static int run() throws Exception {
        checks=0;transforms();statistics();queries();toolIntegration();dense();return checks;
    }
    private static void check(boolean yes,String label){checks++;if(!yes)throw new AssertionError(label);}
    private static void close(double[] a,double[] b,double tolerance,String label){check(a!=null&&b!=null&&a.length==b.length,label+" length");for(int i=0;i<a.length;i++)check(Math.abs(a[i]-b[i])<tolerance,label+" channel "+i+": "+a[i]+" vs "+b[i]);}
    private static JsonObject args(String json){return JsonParser.parseString(json).getAsJsonObject();}
    private static JsonObject query(String json){return MaterialPalette.load().query(args(json));}
    private static JsonObject first(String json){return query(json).getAsJsonArray("matches").get(0).getAsJsonObject();}
    private static void reject(String json){try{query(json);throw new AssertionError("Expected rejection: "+json);}catch(IllegalArgumentException expected){checks++;}}
    private static double[] numbers(JsonElement e){return GSON.fromJson(e,double[].class);}
    private static void transforms() throws Exception {
        try(var stream=PaletteRegressionTests.class.getResourceAsStream("/palette-color-fixtures.json")){
            var cases=JsonParser.parseReader(new InputStreamReader(Objects.requireNonNull(stream),StandardCharsets.UTF_8)).getAsJsonArray();
            for(var fixture:cases){var f=fixture.getAsJsonObject();var space=PaletteColorSpace.parse(f.get("space").getAsString());double[] rgb=numbers(f.get("rgb")),c=space.coordinates(rgb),p=space.project(c,false);
                close(c,numbers(f.get("coordinates")),1e-10,"JS/Java coordinates "+space);close(p,numbers(f.get("projected")),1e-10,"JS/Java projection "+space);close(space.unproject(p),rgb,2e-6,"inverse "+space);
            }
        }
        check(PaletteColorSpace.OKLAB.unproject(new double[]{1.3,1.3,1.3})==null,"out-of-gamut exclusion");
        close(PaletteColorSpace.HSV.project(new double[]{1.0/360,1,1},false),PaletteColorSpace.HSV.project(new double[]{361.0/360,1,1},false),1e-12,"periodic hue");
    }
    private static void statistics(){
        var pixels=List.of(new MaterialStatistics.Texel(1,0,0,1),new MaterialStatistics.Texel(0,1,0,3));
        close(MaterialStatistics.variance(pixels,PaletteColorSpace.SRGB),new double[]{.1875,.1875,0},1e-12,"weighted RGB population variance");
        check(Math.abs(MaterialStatistics.hueVariance(List.of(new double[]{359.0/360,1},new double[]{1.0/360,1}))-1.0/129600)<1e-12,"short hue arc");
        check(Math.abs(MaterialStatistics.hueVariance(List.of(new double[]{0,1},new double[]{.5,1}))-.0625)<1e-12,"antipodal hues");
        var hues=List.of(new double[]{.03,3},new double[]{.4,1},new double[]{.97,2});
        double v=MaterialStatistics.hueVariance(hues),rotated=MaterialStatistics.hueVariance(hues.stream().map(p->new double[]{p[0]+.27,p[1]}).toList());
        check(Math.abs(v-rotated)<1e-12,"rotation invariant circular variance");
        check(MaterialStatistics.variance(List.of(new MaterialStatistics.Texel(.5,.5,.5,1),new MaterialStatistics.Texel(1,0,0,1)),PaletteColorSpace.HSV)[0]==0,"gray excluded from hue variance");
        close(MaterialStatistics.variance(List.of(),PaletteColorSpace.LAB),new double[3],1e-12,"empty sample");
    }
    private static void queries() throws Exception {
        String[][] classes={{"oak_log","cube"},{"rose_bush","planes"},{"red_bed","special"},{"anvil","other"},{"amethyst_cluster","planes"}};
        for(var pair:classes)check(first("{\"mode\":\"materials\",\"query\":\"minecraft:"+pair[0]+"\"}").get("geometry_class").getAsString().equals(pair[1]),"geometry "+pair[0]);
        check(first("{\"query\":\"橡木原木\"}").get("id").getAsString().equals("minecraft:oak_log"),"Chinese exact name");
        check(first("{\"query\":\"5:1\"}").get("id").getAsString().equals("minecraft:spruce_planks"),"legacy metadata exact");
        check(query("{\"query\":\"999:99\"}").getAsJsonArray("matches").isEmpty(),"legacy not fuzzy");
        check(first("{\"query\":\"diamon block\"}").get("id").getAsString().equals("minecraft:diamond_block"),"English typo");
        check(first("{\"query\":\"cake\",\"limit\":16}").getAsJsonArray("members").size()==18,"decorated cakes grouped");
        check(query("{\"query\":\"wool\",\"geometry_class\":\"cube\",\"limit\":16}").getAsJsonArray("matches").size()==16,"dyed wool retained");
        check(query("{\"block_ids\":[\"minecraft:red_terracotta\",\"minecraft:blue_terracotta\"]}").get("filtered_materials").getAsInt()==2,"dyed terracotta retained");
        check(query("{\"block_ids\":[\"minecraft:magenta_stained_glass\"],\"opaque_only\":true}").get("filtered_materials").getAsInt()==0,"translucent filter");
        for(var space:PaletteColorSpace.values()){
            var result=query("{\"mode\":\"nearest\",\"query\":\"#dc203a\",\"color_space\":\""+space.id+"\"}");
            double previous=-1;for(var match:result.getAsJsonArray("matches")){double d=match.getAsJsonObject().get("distance").getAsDouble();check(d>=previous,"nearest sorted "+space);previous=d;}
            var variance=first("{\"mode\":\"nearest\",\"query\":\"0,0,0\",\"color_space\":\""+space.id+"\",\"value_mode\":\"variance\"}");
            check(variance.getAsJsonArray("coordinates").size()==3,"variance axes "+space);
        }
        reject("{\"color_space\":\"wrong\"}");reject("{\"value_mode\":\"wrong\"}");reject("{\"mode\":\"nearest\",\"query\":\"NaN,0,0\"}");
        reject("{\"mode\":\"nearest\",\"query\":\"-1,0,0\",\"value_mode\":\"variance\"}");reject("{\"mode\":\"dense\",\"page_size\":257}");reject("{\"offset\":-1}");reject("{\"limit\":1.5}");
        reject("{\"value_mode\":\"variance\",\"sample\":\"up\"}");
        check(BlockPaletteIndex.load().query("color","#ff0000","",8).matches().size()>0,"legacy CSV query preserved");
    }
    private static void dense(){
        var service=MaterialPalette.load();var filter=args("{\"block_ids\":[\"minecraft:red_wool\",\"minecraft:blue_wool\",\"minecraft:stone\"]}");
        var samples=service.samples(filter,PaletteColorSpace.OKLAB,false,"");long start=System.nanoTime();var cells=service.dense(samples,PaletteColorSpace.OKLAB,false);
        check(cells.size()>samples.size()&&cells.size()<=132651+1163,"bounded inverse grid");
        Set<String> occupied=new HashSet<>(),reserved=new HashSet<>();
        for(var cell:cells){if(!occupied.add(cell.x()+","+cell.y()+","+cell.z()))throw new AssertionError("Duplicate dense cell");if(cell.reserved())reserved.add(cell.id());}
        check(reserved.size()==samples.size(),"every filtered material reserved");
        for(int i=samples.size();i<cells.size();i+=113){var cell=cells.get(i);double[] p={cell.x()*MaterialPalette.PITCH,cell.y()*MaterialPalette.PITCH,cell.z()*MaterialPalette.PITCH};
            check(PaletteColorSpace.OKLAB.unproject(p)!=null,"filled cell in gamut");
            var nearest=samples.stream().min(Comparator.comparingDouble((MaterialPalette.Sample s)->PaletteColorSpace.distanceSquared(s.point(),p)).thenComparing(MaterialPalette.Sample::id)).orElseThrow();
            check(cell.id().equals(nearest.id()),"KD matches brute force");
        }
        check(cells==service.dense(samples,PaletteColorSpace.OKLAB,false),"paged grid cache reused");
        var page=query("{\"mode\":\"dense\",\"block_ids\":[\"minecraft:red_wool\",\"minecraft:blue_wool\",\"minecraft:stone\"],\"page_size\":2}");
        check(page.getAsJsonArray("cells").size()==2&&page.get("next_offset").getAsInt()==2,"bounded pagination");
        check(query("{\"mode\":\"dense\",\"query\":\"999:99\"}").get("total_cells").getAsInt()==0,"empty dense filter");
        var stats=service.samples(filter,PaletteColorSpace.HSV,true,"");var variance=service.dense(stats,PaletteColorSpace.HSV,true);
        check(variance.size()>=132651,"variance fills statistical box");
        System.out.println("Palette dense/variance checks: "+((System.nanoTime()-start)/1_000_000)+" ms");
    }
    private static void toolIntegration() throws Exception {
        var registries=net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
        var context=net.minecraft.commands.CommandBuildContext.simple(registries,net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
        var tool=com.tico.mineagent.agent.MineAgentToolRegistry.create(context).tools().stream().filter(t->t.name().equals("mineagent_block_palette_query")).findFirst().orElseThrow();
        check(tool.readOnly()&&tool.metadata().queryTool(),"shared palette tool remains a read-only query");
        try { tool.handler().execute(null,new JsonObject()); throw new AssertionError("Unauthenticated palette tool accepted"); }
        catch(IllegalStateException expected) { check(true,"registered tools require authenticated player context"); }
        // Exercise the pure palette backend without bypassing the production permission wrapper.
        var backend=com.tico.mineagent.agent.MineAgentToolRegistry.class.getDeclaredMethod("blockPaletteQuery",com.tico.mineagent.agent.AgentToolContext.class,JsonObject.class);
        backend.setAccessible(true);
        var result=(com.tico.mineagent.agent.AgentToolOutput)backend.invoke(null,null,args("{\"mode\":\"nearest\",\"query\":\"#336699\",\"color_space\":\"hsv\"}"));
        check(result.ok()&&result.content().getAsJsonArray("matches").size()==8,"palette backend uses analysis service");
        check(((com.tico.mineagent.agent.AgentToolOutput)backend.invoke(null,null,args("{\"mode\":\"color\",\"query\":\"#336699\"}"))).ok(),"legacy palette defaults remain usable");
        check(query("{\"query\":\"５：１\"}").getAsJsonArray("matches").get(0).getAsJsonObject().get("id").getAsString().equals("minecraft:spruce_planks"),"full-width legacy alias");
        var all=MaterialPalette.load().samples(new JsonObject(),PaletteColorSpace.OKLAB,false,"");
        check(all.size()==806,"all visible material families loaded");
        var full=MaterialPalette.load().dense(all,PaletteColorSpace.OKLAB,false);
        check(full.stream().filter(MaterialPalette.Cell::reserved).map(MaterialPalette.Cell::id).distinct().count()==806,"full catalog dense coverage");
    }
}
