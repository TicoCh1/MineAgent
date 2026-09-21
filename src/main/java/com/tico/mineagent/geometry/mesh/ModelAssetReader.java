package com.tico.mineagent.geometry.mesh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import com.tico.mineagent.geometry.mesh.MeshData.*;

/** Project-confined OBJ/MTL/texture reader. Format support follows MoreScript ObjParser;
 * explicit path, byte and decoded-pixel limits are MineAgent's agent-facing boundary.
 */
public final class ModelAssetReader {
    private static final long MAX_BYTES=8*1024*1024;
    private final Path root;
    private long bytes,pixels;
    private final Map<Path,Texture> textures=new HashMap<>();
    private final Map<String,Material> materials=new HashMap<>();
    private record Material(int rgb,Texture texture) {}
    public ModelAssetReader(Path root) throws IOException {
        this.root=root.toRealPath();
    }
    public Path resolve(Path parent,String name) throws IOException {
        if(name.isBlank()||name.contains("~")||Path.of(name).isAbsolute())throw new IOException("Model assets must use relative paths inside the project's models directory.");
        Path p=parent.resolve(name).normalize();
        if(!p.startsWith(root))throw new IOException("Model asset escaped the project models directory.");
        p=p.toRealPath();if(!p.startsWith(root)||!Files.isRegularFile(p))throw new IOException("Model asset symlink/path escaped the project models directory.");
        return p;
    }
    private List<String> lines(Path p) throws IOException {
        long size=Files.size(p);bytes+=size;if(size>MAX_BYTES||bytes>MAX_BYTES*4)throw new IOException("Model asset byte budget exceeded.");
        return Files.readAllLines(p);
    }
    public MeshData read(String name) throws IOException {
        Path file=resolve(root,name);if(!file.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".obj"))throw new IOException("Only OBJ files are supported.");
        List<Point> vertices=new ArrayList<>();List<UV> uvs=new ArrayList<>();List<Face> faces=new ArrayList<>();String material="";
        int lineNo=0;
        try {
            for(String raw:lines(file)) {
                lineNo++;String line=raw.split("#",2)[0].trim();if(line.isEmpty())continue;
                String[] p=line.split("\\s+");
                switch(p[0]) {
                    case "v" -> {vertices.add(new Point(number(p[1]),number(p[2]),number(p[3])));if(vertices.size()>MeshData.MAX_VERTICES)throw new IOException("Too many OBJ vertices.");}
                    case "vt" -> {uvs.add(new UV(number(p[1]),number(p[2])));if(uvs.size()>65536)throw new IOException("Too many OBJ UVs.");}
                    case "mtllib" -> readMaterials(resolve(file.getParent(),line.substring(6).trim()));
                    case "usemtl" -> material=line.substring(6).trim();
                    case "f" -> {
                        if(p.length<4||p.length>129)throw new IOException("OBJ faces require 3..128 vertices.");
                        int[] ids=new int[p.length-1];UV[] uv=new UV[ids.length];
                        for(int i=0;i<ids.length;i++) {String[] index=p[i+1].split("/",-1);ids[i]=index(index[0],vertices.size());if(index.length>1&&!index[1].isEmpty())uv[i]=uvs.get(index(index[1],uvs.size()));}
                        requireConvexFace(vertices,ids);
                        Material m=materials.getOrDefault(material,new Material(-1,null));
                        for(int i=1;i+1<ids.length;i++)faces.add(new Face(ids[0],ids[i],ids[i+1],m.rgb,m.texture,uv[0],uv[i],uv[i+1]));
                        if(faces.size()>MeshData.MAX_FACES)throw new IOException("Too many OBJ triangles.");
                    }
                    default -> { /* normals, groups and smoothing do not change triangle occupancy */ }
                }
            }
            return new MeshData(vertices,faces);
        } catch(RuntimeException e) {throw new IOException("Invalid OBJ at line "+lineNo+": "+e.getMessage(),e);}
    }
    private static void requireConvexFace(List<Point> v,int[] ids) throws IOException {
        if(ids.length<=3)return;Point a=v.get(ids[0]),normal=null;
        for(int i=1;i+1<ids.length;i++){Point n=v.get(ids[i]).sub(a).cross(v.get(ids[i+1]).sub(a));if(n.length()>1e-10){normal=n.unit();break;}}
        if(normal==null)throw new IOException("Degenerate OBJ polygon.");
        for(int i=0;i<ids.length;i++) {
            Point b=v.get(ids[i]),c=v.get(ids[(i+1)%ids.length]),d=v.get(ids[(i+2)%ids.length]);
            if(Math.abs(normal.dot(b.sub(a)))>1e-5||normal.dot(c.sub(b).cross(d.sub(c)))< -1e-9)
                throw new IOException("Triangulate concave or non-planar OBJ polygons before import.");
        }
    }
    private void readMaterials(Path file) throws IOException {
        String name="";int rgb=-1;Texture texture=null;
        for(String raw:lines(file)) {
            String line=raw.split("#",2)[0].trim();if(line.isEmpty())continue;String[] p=line.split("\\s+");
            switch(p[0]) {
                case "newmtl" -> {if(!name.isEmpty())materials.put(name,new Material(rgb,texture));name=line.substring(6).trim();rgb=-1;texture=null;}
                case "Kd" -> {rgb=0;for(int i=1;i<=3;i++){double c=number(p[i]);if(c<0||c>1)throw new IOException("MTL Kd channels must be 0..1.");rgb=(rgb<<8)|(int)Math.round(c*255);}}
                case "map_Kd" -> {String path=line.substring(6).trim();if(path.startsWith("-"))throw new IOException("MTL map_Kd options are unsupported; bake texture transforms before import.");texture=texture(resolve(file.getParent(),path));}
                default -> {}
            }
        }
        if(!name.isEmpty())materials.put(name,new Material(rgb,texture));
        if(materials.size()>256)throw new IOException("Too many model materials.");
    }
    private Texture texture(Path file) throws IOException {
        if(textures.containsKey(file))return textures.get(file);
        long size=Files.size(file);bytes+=size;if(size>MAX_BYTES||bytes>MAX_BYTES*4)throw new IOException("Texture byte budget exceeded.");
        try(var input=ImageIO.createImageInputStream(file.toFile())) {
            if(input==null)throw new IOException("Cannot read texture.");
            var readers=ImageIO.getImageReaders(input);if(!readers.hasNext())throw new IOException("Unsupported texture format.");
            var reader=readers.next();
            try {reader.setInput(input);int w=reader.getWidth(0),h=reader.getHeight(0);long count=(long)w*h;pixels+=count;
                if(w<1||h<1||count>4_194_304||pixels>8_388_608)throw new IOException("Decoded texture pixel budget exceeded.");
                var image=reader.read(0);Texture result=new Texture(w,h,image.getRGB(0,0,w,h,null,0,w));textures.put(file,result);return result;
            } finally {reader.dispose();}
        }
    }
    private static int index(String value,int size){int n=Integer.parseInt(value);int i=n>0?n-1:size+n;if(n==0||i<0||i>=size)throw new IllegalArgumentException("OBJ index out of range.");return i;}
    private static double number(String s){double n=Double.parseDouble(s);if(!Double.isFinite(n))throw new IllegalArgumentException("Non-finite model value.");return n;}
}
