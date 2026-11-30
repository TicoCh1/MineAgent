package com.tico.mineagent.palette;

import com.google.gson.*;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Immutable bundled material analysis, shared by agent/MCP and future local clients.
 * All coordinates here belong to colour space, never to a Minecraft world.
 */
public final class MaterialPalette {
    public static final String RESOURCE="data/mineagent/block_material_analysis.json";
    public static final double PITCH=.052;
    private static final Gson GSON=new Gson();
    private final List<JsonObject> blocks;
    private final Map<String,List<Cell>> denseCache=new LinkedHashMap<>();
    private static final List<int[]> OFFSETS=offsets();
    private static final class Holder { static final MaterialPalette INSTANCE=new MaterialPalette(); }
    public static MaterialPalette load(){return Holder.INSTANCE;}
    private MaterialPalette(){
        try(var stream=MaterialPalette.class.getClassLoader().getResourceAsStream(RESOURCE)){
            if(stream==null)throw new IllegalStateException("Missing "+RESOURCE);
            JsonObject root=JsonParser.parseReader(new InputStreamReader(stream,StandardCharsets.UTF_8)).getAsJsonObject();
            if(root.get("version").getAsInt()!=1)throw new IllegalStateException("Unsupported material catalog version");
            List<JsonObject> list=new ArrayList<>();for(var e:root.getAsJsonArray("blocks"))list.add(e.getAsJsonObject());
            list.sort(Comparator.comparing(b->b.get("id").getAsString()));blocks=List.copyOf(list);
        }catch(Exception e){throw new IllegalStateException("Cannot load material analysis",e);}
    }
    public record Sample(JsonObject block,List<String> members,double[] coordinates,double[] point) {
        public String id(){return block.get("id").getAsString();}
    }
    public record Cell(int x,int y,int z,String id,boolean reserved) {}
    private static String str(JsonObject o,String key,String fallback){return !o.has(key)||o.get(key).isJsonNull()?fallback:o.get(key).getAsString();}
    private static boolean bool(JsonObject o,String key,boolean fallback){
        if(!o.has(key)||o.get(key).isJsonNull())return fallback;
        if(!o.get(key).isJsonPrimitive()||!o.getAsJsonPrimitive(key).isBoolean())throw new IllegalArgumentException(key+" must be boolean");
        return o.get(key).getAsBoolean();
    }
    private static int integer(JsonObject o,String key,int fallback,int min,int max){
        if(!o.has(key)||o.get(key).isJsonNull())return fallback;
        double v=o.get(key).getAsDouble();if(!Double.isFinite(v)||v!=Math.rint(v)||v<min||v>max)throw new IllegalArgumentException(key+" must be an integer in "+min+".."+max);return (int)v;
    }
    private static String normalize(String text){return java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('_',' ').replace('-',' ').trim().replaceAll("\\s+"," ");}
    /** Exact numeric aliases never fuzzy-match a neighbouring legacy ID. */
    private static double textScore(JsonObject b,String text){
        if(text.isBlank())return 0;
        String q=normalize(text);
        if(q.matches("\\d+(?::\\d+)?")){
            for(var e:b.getAsJsonArray("legacy")){String s=e.getAsString();if(q.equals(s)||(!q.contains(":")&&s.startsWith(q+":")))return 0;}
            return Double.POSITIVE_INFINITY;
        }
        List<String> fields=new ArrayList<>();
        for(String key:List.of("id","name","name_zh","asset_family","geometry_class"))fields.add(normalize(str(b,key,"")));
        if(b.has("tags")&&!b.get("tags").isJsonNull())fields.add(normalize(b.get("tags").toString()));
        if(fields.contains(q))return 0;
        double score=0;
        for(String token:q.split(" ")){
            double best=Double.POSITIVE_INFINITY;
            for(int fieldIndex=0;fieldIndex<fields.size();fieldIndex++){
                String field=fields.get(fieldIndex);double penalty=fieldIndex<3?0:.25;
                if(field.contains(token)){best=Math.min(best,penalty);if(best==0)break;continue;}
                if(token.length()<3)continue;
                for(String word:field.split("[ :/]+")){
                    if(Math.abs(word.length()-token.length())>2)continue;
                    double distance=editDistance(token,word)/(double)Math.max(token.length(),word.length());
                    if(distance<=.34)best=Math.min(best,distance+penalty);
                }
            }
            score+=best;
        }
        return score+.01;
    }
    private static int editDistance(String a,String b){int[] row=new int[b.length()+1];for(int i=0;i<row.length;i++)row[i]=i;
        for(int i=1;i<=a.length();i++){int prev=row[0];row[0]=i;for(int j=1;j<=b.length();j++){int old=row[j];row[j]=Math.min(prev+(a.charAt(i-1)==b.charAt(j-1)?0:1),Math.min(row[j]+1,row[j-1]+1));prev=old;}}return row[b.length()];}
    private static double[] triple(JsonElement e){double[] v=GSON.fromJson(e,double[].class);PaletteColorSpace.triple(v);return v;}
    public List<Sample> samples(JsonObject args,PaletteColorSpace space,boolean variance,String search){
        if(search.length()>128)throw new IllegalArgumentException("Search is limited to 128 characters");
        String geometry=str(args,"geometry_class","all"),face=str(args,"sample","average");
        if(!Set.of("all","cube","planes","special","other").contains(geometry))throw new IllegalArgumentException("Unknown geometry_class");
        if(!Set.of("average","up","down","north","south","east","west").contains(face))throw new IllegalArgumentException("Unknown sample face");
        if(variance&&!face.equals("average"))throw new IllegalArgumentException("Variance describes the whole model; use sample=average");
        boolean opaque=bool(args,"opaque_only",false),tinted=bool(args,"include_tinted",true),group=bool(args,"group_materials",true);
        Set<String> ids=new HashSet<>();
        if(args.has("block_ids")&&!args.get("block_ids").isJsonNull()){
            JsonArray array=args.getAsJsonArray("block_ids");if(array.size()>1163)throw new IllegalArgumentException("Too many block_ids");
            for(var e:array)ids.add(e.getAsString());
        }
        Map<String,List<JsonObject>> groups=new LinkedHashMap<>();
        for(var b:blocks){
            if(!b.get("visible").getAsBoolean()||str(b,"hex","").isEmpty())continue;
            if(!geometry.equals("all")&&!geometry.equals(str(b,"geometry_class","")))continue;
            if(opaque&&(!b.has("alpha")||b.get("alpha").isJsonNull()||b.get("alpha").getAsDouble()<.999))continue;
            if(!tinted&&!str(b,"tint","none").equals("none"))continue;
            if(!ids.isEmpty()&&!ids.contains(str(b,"id","")))continue;
            if(!Double.isFinite(textScore(b,search)))continue;
            String key=str(b,group?"family":"id","");groups.computeIfAbsent(key,k->new ArrayList<>()).add(b);
        }
        Comparator<JsonObject> rank=Comparator.comparingInt((JsonObject b)->b.get("representative_rank").getAsInt()).thenComparingInt(b->str(b,"id","").length()).thenComparing(b->str(b,"id",""));
        List<Sample> result=new ArrayList<>();
        for(var members:groups.values()){
            members.sort(rank);var b=members.getFirst();String hex=str(b,"hex","");
            if(!face.equals("average"))hex=str(b.getAsJsonObject("faces"),face,hex);
            double[] c=variance?triple(b.getAsJsonObject("surface").getAsJsonObject("channelVariance").get(space.id)):space.coordinates(PaletteColorSpace.rgb(hex));
            result.add(new Sample(b.deepCopy(),members.stream().map(m->str(m,"id","")).sorted().toList(),c,space.project(c,variance)));
        }
        result.sort(Comparator.comparing(Sample::id));return List.copyOf(result);
    }
    public JsonObject query(JsonObject args){
        String mode=str(args,"mode","materials");if(!Set.of("materials","nearest","dense").contains(mode))throw new IllegalArgumentException("Unknown analysis mode");
        PaletteColorSpace space=PaletteColorSpace.parse(str(args,"color_space","oklab"));
        String valueMode=str(args,"value_mode","value");if(!Set.of("value","variance").contains(valueMode))throw new IllegalArgumentException("Unknown value_mode");
        boolean variance=valueMode.equals("variance");String query=str(args,"query","");
        String search=mode.equals("nearest")?str(args,"search",""):query;
        List<Sample> samples=samples(args,space,variance,search);
        int limit=integer(args,"limit",8,1,16),offset=integer(args,"offset",0,0,200000);
        JsonObject out=new JsonObject();out.addProperty("mode",mode);out.addProperty("minecraft","1.21.10");out.addProperty("palette_source",RESOURCE);
        out.addProperty("color_space",space.id);out.addProperty("value_mode",valueMode);out.addProperty("filtered_materials",samples.size());out.addProperty("catalog_entries",blocks.size());
        out.addProperty("metric","euclidean_in_projected_space");out.add("variance_scales",GSON.toJsonTree(space.varianceScales()));
        out.add("notes",GSON.toJsonTree(List.of("Read-only material analysis; colour-space cells are not world positions.","Bundled vanilla representative models and first-frame texels, with reference biome tints. No runtime resource-pack sampling.","Hue values use turns; hue variance uses squared shortest arcs. Variance excludes achromatic texels from the hue channel.")));
        if(mode.equals("dense")){
            int count=integer(args,"page_size",128,1,256);List<Cell> cells=dense(samples,space,variance);
            out.addProperty("pitch",PITCH);out.addProperty("reserved_cells",samples.size());out.addProperty("total_cells",cells.size());out.addProperty("offset",offset);
            out.add("cells",GSON.toJsonTree(cells.subList(Math.min(offset,cells.size()),Math.min(offset+count,cells.size()))));
            out.addProperty("next_offset",offset+count<cells.size()?offset+count:-1);
            out.addProperty("coverage","One reserved cell per filtered representative, then inverse nearest fill inside sRGB (variance: statistical box). Seeds may lie outside the gamut after collision resolution.");
            return out;
        }
        List<Sample> ranked=new ArrayList<>(samples);double[] target=null;
        if(mode.equals("nearest")){
            if(query.length()>128)throw new IllegalArgumentException("Target is too long");
            double[] c;
            if(query.startsWith("#")){if(variance)throw new IllegalArgumentException("Variance target must be three channel variances");c=space.coordinates(PaletteColorSpace.rgb(query));}
            else {String[] parts=query.split(",");if(parts.length!=3)throw new IllegalArgumentException("Target: #rrggbb or three native channel coordinates (hue in turns)");c=Arrays.stream(parts).mapToDouble(Double::parseDouble).toArray();}
            target=space.project(c,variance);PaletteColorSpace.triple(target);double[] point=target;
            ranked.sort(Comparator.comparingDouble((Sample s)->PaletteColorSpace.distanceSquared(s.point,point)).thenComparing(Sample::id));
        }else ranked.sort(Comparator.comparingDouble((Sample s)->textScore(s.block,search)).thenComparing(Sample::id));
        JsonArray matches=new JsonArray();
        for(Sample s:ranked.subList(Math.min(offset,ranked.size()),Math.min(offset+limit,ranked.size()))){
            JsonObject b=s.block.deepCopy();b.remove("representative_rank");b.add("members",GSON.toJsonTree(s.members));b.add("coordinates",GSON.toJsonTree(s.coordinates));b.add("projected",GSON.toJsonTree(s.point));
            if(target!=null)b.addProperty("distance",Math.sqrt(PaletteColorSpace.distanceSquared(target,s.point)));matches.add(b);
        }
        out.add("matches",matches);out.addProperty("next_offset",offset+limit<ranked.size()?offset+limit:-1);return out;
    }
    /** Balanced k-d tree: each non-reserved cell gets the nearest actual material. */
    private record Node(Sample sample,int axis,Node left,Node right) {}
    private static Node tree(List<Sample> samples,int depth){
        if(samples.isEmpty())return null;int a=depth%3;var sorted=new ArrayList<>(samples);
        sorted.sort(Comparator.comparingDouble((Sample s)->s.point[a]).thenComparing(Sample::id));int m=sorted.size()/2;
        return new Node(sorted.get(m),a,tree(sorted.subList(0,m),depth+1),tree(sorted.subList(m+1,sorted.size()),depth+1));
    }
    private static Sample nearest(Node n,double[] p,Sample best){
        if(n==null)return best;double d=PaletteColorSpace.distanceSquared(n.sample.point,p),b=best==null?Double.POSITIVE_INFINITY:PaletteColorSpace.distanceSquared(best.point,p);
        if(d<b||(d==b&&n.sample.id().compareTo(best.id())<0))best=n.sample;
        double delta=p[n.axis]-n.sample.point[n.axis];best=nearest(delta<0?n.left:n.right,p,best);
        if(delta*delta<=PaletteColorSpace.distanceSquared(best.point,p))best=nearest(delta<0?n.right:n.left,p,best);return best;
    }
    private static List<int[]> offsets(){List<int[]> list=new ArrayList<>();for(int x=-9;x<=9;x++)for(int y=-9;y<=9;y++)for(int z=-9;z<=9;z++)list.add(new int[]{x,y,z});
        list.sort(Comparator.comparingInt((int[] p)->p[0]*p[0]+p[1]*p[1]+p[2]*p[2]).thenComparingInt(p->p[0]).thenComparingInt(p->p[1]).thenComparingInt(p->p[2]));return List.copyOf(list);}
    private static String key(int x,int y,int z){return x+","+y+","+z;}
    /** At most two cached grids; bounded 51^3 traversal plus <=1,163 reserved seeds. */
    public synchronized List<Cell> dense(List<Sample> samples,PaletteColorSpace space,boolean variance){
        if(samples.isEmpty())return List.of();
        StringJoiner keyParts=new StringJoiner("|",space.id+":"+variance+":","");
        for(Sample s:samples)keyParts.add(s.id()+Arrays.toString(s.point));
        String cacheKey=keyParts.toString();
        if(denseCache.containsKey(cacheKey))return denseCache.get(cacheKey);
        Set<String> occupied=new HashSet<>();List<Cell> cells=new ArrayList<>();
        for(Sample s:samples){
            int[] anchor=new int[3];for(int i=0;i<3;i++)anchor[i]=(int)Math.floor(s.point[i]/PITCH+.5);
            boolean found=false;
            for(int[] d:OFFSETS){int x=anchor[0]+d[0],y=anchor[1]+d[1],z=anchor[2]+d[2];if(occupied.add(key(x,y,z))){cells.add(new Cell(x,y,z,s.id(),true));found=true;break;}}
            if(!found)throw new IllegalStateException("Material seed search exhausted");
        }
        Node tree=tree(samples,0);
        for(int x=-25;x<=25;x++)for(int y=-25;y<=25;y++)for(int z=-25;z<=25;z++){
            if(occupied.contains(key(x,y,z)))continue;double[] point={x*PITCH,y*PITCH,z*PITCH};
            if(!variance&&space.unproject(point)==null)continue;
            cells.add(new Cell(x,y,z,nearest(tree,point,null).id(),false));
        }
        List<Cell> result=List.copyOf(cells);if(denseCache.size()>=2)denseCache.remove(denseCache.keySet().iterator().next());denseCache.put(cacheKey,result);return result;
    }
}
