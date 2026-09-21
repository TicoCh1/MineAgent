package com.tico.mineagent.geometry.mesh;

import java.util.ArrayList;
import java.util.List;

/** Validated, immutable triangle geometry in continuous block-space coordinates. */
public record MeshData(List<Point> vertices, List<Face> faces) {
    public static final int MAX_VERTICES = 8192;
    public static final int MAX_FACES = 16384;
    public MeshData {
        vertices = List.copyOf(vertices);
        faces = List.copyOf(faces);
        if (vertices.size() < 3 || vertices.size() > MAX_VERTICES || faces.isEmpty() || faces.size() > MAX_FACES)
            throw new IllegalArgumentException("Mesh requires 3..8192 vertices and 1..16384 triangles.");
        for (Point p : vertices) if (!Double.isFinite(p.x) || !Double.isFinite(p.y) || !Double.isFinite(p.z)
                || Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z))) > 30_000_000)
            throw new IllegalArgumentException("Mesh coordinates must be finite and within world-coordinate range.");
        for (Face f : faces) for (int i : new int[]{f.a, f.b, f.c})
            if (i < 0 || i >= vertices.size()) throw new IllegalArgumentException("Triangle index out of range.");
    }
    public record Point(double x, double y, double z) {
        public Point add(Point p) { return new Point(x+p.x, y+p.y, z+p.z); }
        public Point sub(Point p) { return new Point(x-p.x, y-p.y, z-p.z); }
        public Point mul(double s) { return new Point(x*s, y*s, z*s); }
        public double dot(Point p) { return x*p.x+y*p.y+z*p.z; }
        public Point cross(Point p) { return new Point(y*p.z-z*p.y,z*p.x-x*p.z,x*p.y-y*p.x); }
        public double length() { return Math.sqrt(dot(this)); }
        public Point unit() { double l=length(); return l < 1e-12 ? new Point(0,1,0) : mul(1/l); }
    }
    public record UV(double u,double v) {}
    public record Face(int a, int b, int c, int rgb, Texture texture, UV ua, UV ub, UV uc) {
        public Face(int a,int b,int c) { this(a,b,c,-1); }
        public Face(int a,int b,int c,int rgb) { this(a,b,c,rgb,null,null,null,null); }
        public int color(double u,double v,double w) {
            return texture==null||ua==null||ub==null||uc==null?rgb:texture.sample(ua.u*u+ub.u*v+uc.u*w,ua.v*u+ub.v*v+uc.v*w);
        }
    }
    public static final class Texture {
        private final int width,height;
        private final int[] pixels;
        public Texture(int width,int height,int[] pixels) { this.width=width;this.height=height;this.pixels=pixels.clone(); }
        public int sample(double u,double v) {
            double x=(u-Math.floor(u))*(width-1),y=(1-(v-Math.floor(v)))*(height-1);
            int ix=(int)x,iy=(int)y,jx=Math.min(ix+1,width-1),jy=Math.min(iy+1,height-1);
            double dx=x-ix,dy=y-iy;int out=0;
            for(int shift:new int[]{16,8,0}) {
                double a=((pixels[iy*width+ix]>>shift)&255)*(1-dx)+((pixels[iy*width+jx]>>shift)&255)*dx;
                double b=((pixels[jy*width+ix]>>shift)&255)*(1-dx)+((pixels[jy*width+jx]>>shift)&255)*dx;
                out|=((int)Math.round(a*(1-dy)+b*dy))<<shift;
            }
            return out;
        }
    }
    public Point min() { return bounds(false); }
    public Point max() { return bounds(true); }
    /** Weld coincident OBJ seams for topology validation without changing UV/material seams. */
    public void requireClosed() {
        java.util.Map<String,Integer> welded=new java.util.HashMap<>();int[] ids=new int[vertices.size()];
        for(int i=0;i<ids.length;i++){Point p=vertices.get(i);String key=Math.round(p.x*1e8)+":"+Math.round(p.y*1e8)+":"+Math.round(p.z*1e8);ids[i]=welded.computeIfAbsent(key,k->welded.size());}
        java.util.Map<Long,Integer> edges=new java.util.HashMap<>();
        for(Face f:faces){int a=ids[f.a],b=ids[f.b],c=ids[f.c];
            if(a==b||b==c||c==a||vertices.get(f.b).sub(vertices.get(f.a)).cross(vertices.get(f.c).sub(vertices.get(f.a))).length()<1e-12)
                throw new IllegalArgumentException("Solid fitting requires nondegenerate triangles.");
            for(int[] e:new int[][]{{a,b},{b,c},{c,a}}){long key=((long)Math.min(e[0],e[1])<<32)|(Math.max(e[0],e[1])&0xffffffffL);edges.merge(key,1,Integer::sum);}
        }
        if(edges.values().stream().anyMatch(n->n!=2))throw new IllegalArgumentException("Solid fitting requires a closed manifold mesh. Close the OBJ or use a thick surface tool.");
    }
    private Point bounds(boolean max) {
        double x=max?-Double.MAX_VALUE:Double.MAX_VALUE,y=x,z=x;
        for(Point p:vertices) { x=max?Math.max(x,p.x):Math.min(x,p.x); y=max?Math.max(y,p.y):Math.min(y,p.y); z=max?Math.max(z,p.z):Math.min(z,p.z); }
        return new Point(x,y,z);
    }
    /** Scale about the local origin, then yaw(Y), pitch(X), roll(Z), then translate. */
    public MeshData transform(Point origin, Point scale, Point angles) {
        if (scale.x<=0 || scale.y<=0 || scale.z<=0) throw new IllegalArgumentException("Scale components must be positive.");
        double cy=Math.cos(Math.toRadians(angles.x)),sy=Math.sin(Math.toRadians(angles.x));
        double cp=Math.cos(Math.toRadians(angles.y)),sp=Math.sin(Math.toRadians(angles.y));
        double cr=Math.cos(Math.toRadians(angles.z)),sr=Math.sin(Math.toRadians(angles.z));
        List<Point> result=new ArrayList<>();
        for(Point p:vertices) {
            double x=p.x*scale.x,y=p.y*scale.y,z=p.z*scale.z;
            double x1=x*cy-z*sy,z1=x*sy+z*cy,y2=y*cp-z1*sp,z2=y*sp+z1*cp;
            result.add(new Point(x1*cr-y2*sr+origin.x,x1*sr+y2*cr+origin.y,z2+origin.z));
        }
        return new MeshData(result,faces);
    }
}
