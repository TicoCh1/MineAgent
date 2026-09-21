package com.tico.mineagent.geometry.mesh;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.MeshData.Face;

/** Headless equivalents of MoreScript's control-point modelling modes.
 * Its ModellingTool.java supplies the behavioural reference (GPL-3.0-or-later).
 * MineAgent uses an incremental hull and explicit control nets instead of Axiom/QuickHull UI state.
 */
public final class SurfaceMeshes {
    public static final List<String> MODES=List.of("convex_hull","surface","triangle_strip","triangle_fan","bilinear","catmull_rom","bezier");
    public static MeshData create(String mode,List<Point> points,int rows,int columns,int subdivisions,double thickness,String axis) {
        if(points.size()<3||points.size()>256) throw new IllegalArgumentException("Use 3..256 control points.");
        if(mode.equals("convex_hull")) return hull(points);
        if(!Double.isFinite(thickness)||thickness<=0||thickness>64) throw new IllegalArgumentException("Surface thickness must be >0 and <=64.");
        if(!axis.equals("normal")&&!axis.equals("y")) throw new IllegalArgumentException("thickness_axis must be normal or y.");
        if(subdivisions<1||subdivisions>32) throw new IllegalArgumentException("subdivisions must be 1..32.");
        List<Point> v=new ArrayList<>(points); List<Face> f=new ArrayList<>();
        switch(mode) {
            case "triangle_fan" -> { for(int i=1;i+1<v.size();i++) f.add(new Face(0,i,i+1)); }
            case "triangle_strip" -> { for(int i=0;i+2<v.size();i++) f.add(i%2==0?new Face(i,i+1,i+2):new Face(i+1,i,i+2)); }
            case "surface" -> f.addAll(polygon(points));
            case "bilinear","catmull_rom","bezier" -> {
                if(rows<2||columns<2||rows>16||columns>16||rows*columns!=points.size())
                    throw new IllegalArgumentException("Control net requires rows/columns 2..16 and exactly rows*columns points in row-major order.");
                v.clear();
                for(int y=0;y<=subdivisions;y++) for(int x=0;x<=subdivisions;x++)
                    v.add(grid(points,rows,columns,x/(double)subdivisions,y/(double)subdivisions,mode));
                int stride=subdivisions+1;
                for(int y=0;y<subdivisions;y++) for(int x=0;x<subdivisions;x++) {
                    int a=y*stride+x,b=a+1,c=a+stride,d=c+1;
                    f.add(new Face(a,b,d));f.add(new Face(a,d,c));
                }
            }
            default -> throw new IllegalArgumentException("Unknown modelling mode: "+mode);
        }
        return thicken(v,f,thickness,axis);
    }
    private static Point grid(List<Point> p,int rows,int cols,double u,double v,String mode) {
        List<Point> curve=new ArrayList<>();
        for(int r=0;r<rows;r++) curve.add(interpolate(p.subList(r*cols,(r+1)*cols),u,mode));
        return interpolate(curve,v,mode);
    }
    private static Point interpolate(List<Point> p,double t,String mode) {
        if(mode.equals("bezier")) {
            Point[] a=p.toArray(Point[]::new);
            for(int n=a.length-1;n>0;n--) for(int i=0;i<n;i++) a[i]=a[i].mul(1-t).add(a[i+1].mul(t));
            return a[0];
        }
        double scaled=t*(p.size()-1);int i=Math.min((int)scaled,p.size()-2);double f=scaled-i;
        Point b=p.get(i),c=p.get(i+1);
        if(mode.equals("bilinear")) return b.mul(1-f).add(c.mul(f));
        Point a=p.get(Math.max(0,i-1)),d=p.get(Math.min(p.size()-1,i+2));
        return b.mul(2).add(c.sub(a).mul(f)).add(a.mul(2).sub(b.mul(5)).add(c.mul(4)).sub(d).mul(f*f))
                .add(a.mul(-1).add(b.mul(3)).sub(c.mul(3)).add(d).mul(f*f*f)).mul(.5);
    }
    private static List<Face> polygon(List<Point> p) {
        List<Integer> ids=new ArrayList<>();for(int i=0;i<p.size();i++) ids.add(i);
        double area=0;for(int i=0;i<p.size();i++) { Point a=p.get(i),b=p.get((i+1)%p.size());area+=a.x()*b.z()-b.x()*a.z(); }
        if(Math.abs(area)<1e-9) throw new IllegalArgumentException("surface requires a nondegenerate simple XZ polygon; use triangle_fan/strip for other planes.");
        if(area<0) java.util.Collections.reverse(ids);
        List<Face> f=new ArrayList<>();
        while(ids.size()>3) {
            boolean found=false;
            for(int j=0;j<ids.size();j++) {
                int a=ids.get((j+ids.size()-1)%ids.size()),b=ids.get(j),c=ids.get((j+1)%ids.size());
                if(cross2(p.get(a),p.get(b),p.get(c))<=1e-10) continue;
                boolean occupied=false;
                for(int k:ids) if(k!=a&&k!=b&&k!=c&&cross2(p.get(a),p.get(b),p.get(k))>=-1e-10
                        &&cross2(p.get(b),p.get(c),p.get(k))>=-1e-10&&cross2(p.get(c),p.get(a),p.get(k))>=-1e-10) { occupied=true;break; }
                if(!occupied) { f.add(new Face(a,b,c));ids.remove(j);found=true;break; }
            }
            if(!found) throw new IllegalArgumentException("Cannot triangulate polygon: check duplicates, collinear edges and self intersections.");
        }
        f.add(new Face(ids.get(0),ids.get(1),ids.get(2)));return f;
    }
    private static double cross2(Point a,Point b,Point c) { return (b.x()-a.x())*(c.z()-a.z())-(b.z()-a.z())*(c.x()-a.x()); }
    public static MeshData thicken(List<Point> top,List<Face> triangles,double thickness,String axis) {
        Point[] normals=new Point[top.size()];java.util.Arrays.fill(normals,new Point(0,0,0));
        Map<Long,int[]> edges=new LinkedHashMap<>();Map<Long,Integer> counts=new LinkedHashMap<>();
        for(Face f:triangles) {
            Point n=top.get(f.b()).sub(top.get(f.a())).cross(top.get(f.c()).sub(top.get(f.a())));
            if(n.length()<1e-12) throw new IllegalArgumentException("Degenerate surface triangle.");
            for(int i:new int[]{f.a(),f.b(),f.c()}) normals[i]=normals[i].add(n);
            for(int[] e:new int[][]{{f.a(),f.b()},{f.b(),f.c()},{f.c(),f.a()}}) { long key=edge(e[0],e[1]);edges.put(key,e);counts.merge(key,1,Integer::sum); }
        }
        List<Point> v=new ArrayList<>(top);int size=top.size();
        for(int i=0;i<size;i++) v.add(top.get(i).sub((axis.equals("y")?new Point(0,1,0):normals[i].unit()).mul(thickness)));
        List<Face> f=new ArrayList<>(triangles);
        for(Face t:triangles) f.add(new Face(t.c()+size,t.b()+size,t.a()+size,t.rgb()));
        for(var e:edges.entrySet()) {
            if(counts.get(e.getKey())>2) throw new IllegalArgumentException("Non-manifold surface edge.");
            if(counts.get(e.getKey())==1) { int a=e.getValue()[0],b=e.getValue()[1];f.add(new Face(a,b+size,b));f.add(new Face(a,a+size,b+size)); }
        }
        return new MeshData(v,f);
    }
    private static long edge(int a,int b) { return ((long)Math.min(a,b)<<32)|(Math.max(a,b)&0xffffffffL); }
    public static MeshData hull(List<Point> input) {
        List<Point> p=new ArrayList<>(new LinkedHashSet<>(input));
        if(p.size()<4||p.size()>256) throw new IllegalArgumentException("Convex hull requires 4..256 distinct points.");
        int a=0,b=1,c=-1,d=-1;double best=-1;
        for(int i=1;i<p.size();i++) { double n=p.get(i).sub(p.get(a)).length();if(n>best) {best=n;b=i;} }
        best=-1;Point ab=p.get(b).sub(p.get(a));
        for(int i=0;i<p.size();i++) { double n=ab.cross(p.get(i).sub(p.get(a))).length();if(n>best) {best=n;c=i;} }
        if(best<1e-9) throw new IllegalArgumentException("Hull points are collinear.");
        Point normal=ab.cross(p.get(c).sub(p.get(a))).unit();best=-1;
        for(int i=0;i<p.size();i++) {double n=Math.abs(normal.dot(p.get(i).sub(p.get(a))));if(n>best) {best=n;d=i;} }
        if(best<1e-9) throw new IllegalArgumentException("Hull points are coplanar; use a surface mode with thickness.");
        Point inside=p.get(a).add(p.get(b)).add(p.get(c)).add(p.get(d)).mul(.25);
        List<Face> f=new ArrayList<>();
        for(Face t:List.of(new Face(a,b,c),new Face(a,d,b),new Face(b,d,c),new Face(c,d,a))) f.add(orient(t,p,inside));
        for(int i=0;i<p.size();i++) {
            if(i==a||i==b||i==c||i==d) continue;
            List<Face> visible=new ArrayList<>();Map<Long,int[]> horizon=new LinkedHashMap<>();
            for(Face t:f) if(side(t,p,p.get(i))>1e-9) {
                visible.add(t);
                for(int[] e:new int[][]{{t.a(),t.b()},{t.b(),t.c()},{t.c(),t.a()}}) {long k=edge(e[0],e[1]);if(horizon.containsKey(k)) horizon.remove(k);else horizon.put(k,e);}
            }
            f.removeAll(visible);
            for(int[] e:horizon.values()) f.add(orient(new Face(e[0],e[1],i),p,inside));
        }
        return new MeshData(p,f);
    }
    private static double side(Face f,List<Point> p,Point q) { Point a=p.get(f.a());return p.get(f.b()).sub(a).cross(p.get(f.c()).sub(a)).unit().dot(q.sub(a)); }
    private static Face orient(Face f,List<Point> p,Point inside) { return side(f,p,inside)>0?new Face(f.a(),f.c(),f.b()):f; }
    private SurfaceMeshes() {}
}
