package com.tico.mineagent.geometry.mesh;

import java.util.ArrayList;
import java.util.List;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.MeshData.Face;

/**
 * Shape mesh formulas adapted from TangciSC/MoreScript ShapeTool.java.
 * Copyright (c) 2026 Tang; GPL-3.0-or-later. Modified 2026-09-05 for MineAgent:
 * remove Axiom/UI dependencies, validate inputs, fix duplicated sphere pole ring,
 * and use a shared continuous-coordinate transform. See THIRD_PARTY_NOTICES.md.
 */
public final class ShapeMeshes {
    /** Normalize a primitive into continuous bounds; integer inclusive boxes use max + 1. */
    public static MeshData inscribe(MeshData mesh,Point min,Point max) {
        Point from=mesh.min(),size=mesh.max().sub(from),target=max.sub(min);
        if(target.x()<=0||target.y()<=0||target.z()<=0)throw new IllegalArgumentException("Shape bounds must have positive volume.");
        Point scale=new Point(target.x()/size.x(),target.y()/size.y(),target.z()/size.z());
        return mesh.transform(new Point(min.x()-from.x()*scale.x(),min.y()-from.y()*scale.y(),min.z()-from.z()*scale.z()),scale,new Point(0,0,0));
    }
    public static final List<String> TYPES=List.of("sphere","box","octahedron","cylinder","supersphere",
        "supercylinder","capsule","tube","pyramid","icosahedron","ring","cone");
    public static final class ShapeData {
        public double radius=4,height=6,exponent=2,innerRadius=1,baseSize=4;
        public int sides=4,segments=16,ringSegs=24,ringTubeSegs=12;
        public double ringMajorR=4,ringMinorR=1,coneTopR=0,coneBottomR=4;
    }
    private static final class Point3d {
        double x,y,z;
        Point3d(double x,double y,double z) { this.x=x;this.y=y;this.z=z; }
    }
    private record MeshResult(Point3d[] vertices,int[][] faces) {}
    // Rotation is applied once, together with scaling/translation, by MeshData.transform.
    private static void rotatePoint(ShapeData unused,Point3d point) {}
    public static MeshData create(String type,ShapeData sd) {
        for(double n:new double[]{sd.radius,sd.height,sd.exponent,sd.innerRadius,sd.baseSize,sd.ringMajorR,sd.ringMinorR,sd.coneBottomR})
            if(!Double.isFinite(n)||n<=0||n>512) throw new IllegalArgumentException("Shape dimensions must be finite, positive and <=512.");
        if(!Double.isFinite(sd.coneTopR)||sd.coneTopR<0||sd.coneTopR>512) throw new IllegalArgumentException("top_radius must be 0..512.");
        for(int n:new int[]{sd.segments,sd.ringSegs,sd.ringTubeSegs}) if(n<4||n>48) throw new IllegalArgumentException("Segments must be 4..48.");
        if(sd.sides<3||sd.sides>16) throw new IllegalArgumentException("Sides must be 3..16.");
        if(type.equals("tube")&&sd.innerRadius>=sd.radius) throw new IllegalArgumentException("inner_radius must be smaller than radius.");
        MeshResult m=switch(type) {
            case "sphere" -> computeSphere(sd,0,0,0); case "box" -> computeBox(sd,0,0,0);
            case "octahedron" -> computeOctahedron(sd,0,0,0); case "cylinder" -> computeCylinder(sd,0,0,0);
            case "supersphere" -> computeSupersphere(sd,0,0,0); case "supercylinder" -> computeSupercylinder(sd,0,0,0);
            case "capsule" -> computeCapsule(sd,0,0,0); case "tube" -> computeTube(sd,0,0,0);
            case "pyramid" -> computePyramid(sd,0,0,0); case "icosahedron" -> computeIcosahedron(sd,0,0,0);
            case "ring" -> computeRing(sd,0,0,0); case "cone" -> computeCone(sd,0,0,0);
            default -> throw new IllegalArgumentException("Unknown shape: "+type);
        };
        List<Point> v=new ArrayList<>(); List<Face> f=new ArrayList<>();
        double factor=List.of("box","octahedron","icosahedron").contains(type)?sd.radius:1;
        for(Point3d p:m.vertices) v.add(new Point(p.x*factor,p.y*factor,p.z*factor));
        for(int[] face:m.faces) for(int i=1;i+1<face.length;i++) f.add(new Face(face[0],face[i],face[i+1]));
        return new MeshData(v,f);
    }
    private static MeshResult computeSphere(ShapeData sd, double cx, double cy, double cz) {
        int segs = Math.max(sd.segments, 4);
        int stacks = segs, slices = segs;
        double r = Math.max(sd.radius, 0.5);
        int nv = 2 + (stacks+1)*slices;
        Point3d[] vs = new Point3d[nv];
        Point3d tp = new Point3d(0, r, 0); rotatePoint(sd, tp); vs[0] = new Point3d(cx+tp.x, cy+tp.y, cz+tp.z);
        Point3d bp = new Point3d(0, -r, 0); rotatePoint(sd, bp); vs[1] = new Point3d(cx+bp.x, cy+bp.y, cz+bp.z);
        int vi = 2;
        for (int si = 0; si <= stacks; si++) {
            double phi = Math.PI * (si+1)/(stacks+2);
            double sy = Math.cos(phi)*r, sr = Math.sin(phi)*r;
            for (int ti = 0; ti < slices; ti++) {
                double th = ti*Math.PI*2/slices;
                Point3d pt = new Point3d(Math.cos(th)*sr, sy, Math.sin(th)*sr);
                rotatePoint(sd, pt); vs[vi++] = new Point3d(cx+pt.x, cy+pt.y, cz+pt.z);
            }
        }
        List<int[]> fs = new ArrayList<>();
        for (int ti = 0; ti < slices; ti++) { int nt = (ti+1)%slices; fs.add(new int[]{0,2+ti,2+nt}); }
        for (int ti = 0; ti < slices; ti++) { int nt = (ti+1)%slices; fs.add(new int[]{1,2+stacks*slices+nt,2+stacks*slices+ti}); }
        for (int si = 0; si < stacks; si++) {
            for (int ti = 0; ti < slices; ti++) {
                int nt = (ti+1)%slices;
                int a=2+si*slices+ti, b=2+si*slices+nt, c=2+(si+1)*slices+ti, d=2+(si+1)*slices+nt;
                fs.add(new int[]{a,b,d,c});
            }
        }
        return new MeshResult(vs, fs.toArray(new int[0][]));
    }

    private static MeshResult computeBox(ShapeData sd, double cx, double cy, double cz) {
        Point3d[] vs = new Point3d[8];
        int[] ix={0,1,1,0,0,1,1,0}, iy={0,0,1,1,0,0,1,1}, iz={0,0,0,0,1,1,1,1};
        for (int i=0;i<8;i++) {
            Point3d pt = new Point3d((ix[i]-0.5)*2, (iy[i]-0.5)*2, (iz[i]-0.5)*2);
            rotatePoint(sd,pt);
            vs[i]=new Point3d(cx+pt.x, cy+pt.y, cz+pt.z);
        }
        int[][] qs = {{0,1,2,3},{4,7,6,5},{0,4,5,1},{3,2,6,7},{0,3,7,4},{1,5,6,2}};
        return new MeshResult(vs, qs);
    }

    private static MeshResult computeOctahedron(ShapeData sd, double cx, double cy, double cz) {
        Point3d[] base = { new Point3d(0,1,0),new Point3d(0,-1,0), new Point3d(1,0,0),new Point3d(-1,0,0), new Point3d(0,0,1),new Point3d(0,0,-1) };
        Point3d[] vs = new Point3d[6];
        for (int i=0;i<6;i++) { Point3d pt = base[i]; rotatePoint(sd,pt); vs[i]=new Point3d(cx+pt.x, cy+pt.y, cz+pt.z); }
        int[][] tri = {{0,2,4},{0,4,3},{0,3,5},{0,5,2},{1,4,2},{1,3,4},{1,5,3},{1,2,5}};
        return new MeshResult(vs, tri);
    }

    private static MeshResult computeCylinder(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,4); double r=Math.max(sd.radius,0.5), h=sd.height, hh=h/2;
        Point3d[] vs = new Point3d[segs*2+2];
        Point3d tc = new Point3d(0,hh,0); rotatePoint(sd,tc); vs[0]=new Point3d(cx+tc.x, cy+tc.y, cz+tc.z);
        Point3d bc = new Point3d(0,-hh,0); rotatePoint(sd,bc); vs[1]=new Point3d(cx+bc.x, cy+bc.y, cz+bc.z);
        for (int i=0;i<segs;i++) { double a=i*Math.PI*2/segs;
            Point3d t=new Point3d(Math.cos(a)*r,hh,Math.sin(a)*r); rotatePoint(sd,t); vs[2+i]=new Point3d(cx+t.x,cy+t.y,cz+t.z);
            Point3d b=new Point3d(Math.cos(a)*r,-hh,Math.sin(a)*r); rotatePoint(sd,b); vs[2+segs+i]=new Point3d(cx+b.x,cy+b.y,cz+b.z);
        }
        List<int[]> fs = new ArrayList<>();
        for (int i=0;i<segs;i++) { int n=(i+1)%segs; fs.add(new int[]{0,2+n,2+i}); fs.add(new int[]{1,2+segs+i,2+segs+n}); fs.add(new int[]{2+i,2+n,2+segs+n,2+segs+i}); }
        return new MeshResult(vs, fs.toArray(new int[0][]));
    }

    private static double sphPow(double v, double e) { return Math.pow(Math.abs(v), e); }

    private static MeshResult computeSupersphere(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,4); double r=Math.max(sd.radius,0.5), e=Math.max(sd.exponent,0.1f);
        int stacks=segs,slices=segs;
        Point3d[] vs = new Point3d[2+(stacks+1)*slices];
        Point3d tp=new Point3d(0,r,0); rotatePoint(sd,tp); vs[0]=new Point3d(cx+tp.x,cy+tp.y,cz+tp.z);
        Point3d bp=new Point3d(0,-r,0); rotatePoint(sd,bp); vs[1]=new Point3d(cx+bp.x,cy+bp.y,cz+bp.z);
        int vi=2;
        for(int si=0;si<=stacks;si++){double phi=Math.PI*(si+1)/(stacks+2);double sy=sphPow(Math.cos(phi),e)*r*Math.signum(Math.cos(phi)),sr=sphPow(Math.sin(phi),e)*r;
        for(int ti=0;ti<slices;ti++){double th=ti*Math.PI*2/slices;double sx=sphPow(Math.cos(th),e)*sr,sz=sphPow(Math.sin(th),e)*sr;
        Point3d pt=new Point3d(sx*Math.signum(Math.cos(th)),sy,sz*Math.signum(Math.sin(th)));rotatePoint(sd,pt);vs[vi++]=new Point3d(cx+pt.x,cy+pt.y,cz+pt.z);}}
        List<int[]> fs=new ArrayList<>();
        for(int ti=0;ti<slices;ti++){int nt=(ti+1)%slices;fs.add(new int[]{0,2+ti,2+nt});}
        for(int ti=0;ti<slices;ti++){int nt=(ti+1)%slices;fs.add(new int[]{1,2+stacks*slices+nt,2+stacks*slices+ti});}
        for(int si=0;si<stacks;si++)for(int ti=0;ti<slices;ti++){int nt=(ti+1)%slices;int a=2+si*slices+ti,b=2+si*slices+nt,c=2+(si+1)*slices+ti,d=2+(si+1)*slices+nt;fs.add(new int[]{a,b,d,c});}
        return new MeshResult(vs,fs.toArray(new int[0][]));
    }

    private static MeshResult computeSupercylinder(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,4); double r=Math.max(sd.radius,0.5),h=sd.height,e=Math.max(sd.exponent,0.1f),hh=h/2;
        Point3d[] vs=new Point3d[segs*2+2];
        Point3d tc=new Point3d(0,hh,0); rotatePoint(sd,tc); vs[0]=new Point3d(cx+tc.x,cy+tc.y,cz+tc.z);
        Point3d bc=new Point3d(0,-hh,0); rotatePoint(sd,bc); vs[1]=new Point3d(cx+bc.x,cy+bc.y,cz+bc.z);
        for(int i=0;i<segs;i++){double th=i*Math.PI*2/segs;double sx=sphPow(Math.cos(th),e)*r*Math.signum(Math.cos(th)),sz=sphPow(Math.sin(th),e)*r*Math.signum(Math.sin(th));
        Point3d tp=new Point3d(sx,hh,sz); rotatePoint(sd,tp); vs[2+i]=new Point3d(cx+tp.x,cy+tp.y,cz+tp.z);
        Point3d bp=new Point3d(sx,-hh,sz); rotatePoint(sd,bp); vs[2+segs+i]=new Point3d(cx+bp.x,cy+bp.y,cz+bp.z);}
        List<int[]> fs=new ArrayList<>();
        for(int i=0;i<segs;i++){int n=(i+1)%segs;fs.add(new int[]{0,2+n,2+i});fs.add(new int[]{1,2+segs+i,2+segs+n});fs.add(new int[]{2+i,2+n,2+segs+n,2+segs+i});}
        return new MeshResult(vs,fs.toArray(new int[0][]));
    }

    private static MeshResult computeCapsule(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,4); double r=Math.max(sd.radius,0.5),h=Math.max(sd.height,0.1f),hh=h/2;
        int hemiSegs=Math.max(segs/2,2);
        List<Point3d> vl=new ArrayList<>(); List<int[]> fs=new ArrayList<>();

        Point3d ta=new Point3d(0,hh+r,0); rotatePoint(sd,ta); int topApex=vl.size(); vl.add(new Point3d(cx+ta.x,cy+ta.y,cz+ta.z));
        for(int si=1;si<=hemiSegs;si++){double phi=si*Math.PI/2/hemiSegs;double ry=Math.sin(phi)*r,yOff=Math.cos(phi)*r;for(int ti=0;ti<segs;ti++){double th=ti*Math.PI*2/segs;Point3d p=new Point3d(Math.cos(th)*ry,hh+yOff,Math.sin(th)*ry);rotatePoint(sd,p);vl.add(new Point3d(cx+p.x,cy+p.y,cz+p.z));}}
        for(int si=hemiSegs;si>=1;si--){double phi=si*Math.PI/2/hemiSegs;double ry=Math.sin(phi)*r,yOff=Math.cos(phi)*r;for(int ti=0;ti<segs;ti++){double th=ti*Math.PI*2/segs;Point3d p=new Point3d(Math.cos(th)*ry,-hh-yOff,Math.sin(th)*ry);rotatePoint(sd,p);vl.add(new Point3d(cx+p.x,cy+p.y,cz+p.z));}}
        Point3d ba=new Point3d(0,-hh-r,0); rotatePoint(sd,ba); int botApex=vl.size(); vl.add(new Point3d(cx+ba.x,cy+ba.y,cz+ba.z));

        int topRing0=topApex+1; for(int ti=0;ti<segs;ti++){int nt=(ti+1)%segs;fs.add(new int[]{topApex,topRing0+ti,topRing0+nt});}
        int ringCount=hemiSegs*2; for(int ri=0;ri<ringCount-1;ri++){int ra=topRing0+ri*segs,rb=ra+segs;for(int ti=0;ti<segs;ti++){int nt=(ti+1)%segs;fs.add(new int[]{ra+ti,ra+nt,rb+nt,rb+ti});}}
        int botRing0=topRing0+(ringCount-1)*segs; for(int ti=0;ti<segs;ti++){int nt=(ti+1)%segs;fs.add(new int[]{botApex,botRing0+nt,botRing0+ti});}
        return new MeshResult(vl.toArray(new Point3d[0]),fs.toArray(new int[0][]));
    }

    private static MeshResult computeTube(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,4); double or=Math.max(sd.radius,0.5),ir=Math.max(sd.innerRadius,0.1);
        if(ir>=or)ir=or*0.3;double h=sd.height,hh=h/2;
        Point3d[] vs=new Point3d[segs*4];
        for(int i=0;i<segs;i++){double th=i*Math.PI*2/segs;double cox=Math.cos(th)*or,coz=Math.sin(th)*or;double cix=Math.cos(th)*ir,ciz=Math.sin(th)*ir;
            Point3d ot=new Point3d(cox,hh,coz);rotatePoint(sd,ot);vs[i*4]=new Point3d(cx+ot.x,cy+ot.y,cz+ot.z);
            Point3d ob=new Point3d(cox,-hh,coz);rotatePoint(sd,ob);vs[i*4+1]=new Point3d(cx+ob.x,cy+ob.y,cz+ob.z);
            Point3d it=new Point3d(cix,hh,ciz);rotatePoint(sd,it);vs[i*4+2]=new Point3d(cx+it.x,cy+it.y,cz+it.z);
            Point3d ib=new Point3d(cix,-hh,ciz);rotatePoint(sd,ib);vs[i*4+3]=new Point3d(cx+ib.x,cy+ib.y,cz+ib.z);}
        List<int[]> fs=new ArrayList<>();
        for(int i=0;i<segs;i++){int n=(i+1)%segs;
            fs.add(new int[]{i*4,n*4,n*4+1,i*4+1});
            fs.add(new int[]{i*4+2,i*4+3,n*4+3,n*4+2});
            fs.add(new int[]{i*4,i*4+2,n*4+2,n*4});
            fs.add(new int[]{i*4+1,n*4+1,n*4+3,i*4+3});}
        return new MeshResult(vs,fs.toArray(new int[0][]));
    }

    private static MeshResult computePyramid(ShapeData sd, double cx, double cy, double cz) {
        int sides=Math.max(Math.min(sd.sides,16),3);double base=Math.max(sd.baseSize,0.5),h=sd.height,hh=h/2;
        Point3d[] vs=new Point3d[sides+2];
        Point3d tc=new Point3d(0,hh,0); rotatePoint(sd,tc); vs[0]=new Point3d(cx+tc.x,cy+tc.y,cz+tc.z);
        Point3d bc=new Point3d(0,-hh,0); rotatePoint(sd,bc); vs[1]=new Point3d(cx+bc.x,cy+bc.y,cz+bc.z);
        for(int i=0;i<sides;i++){double a=i*Math.PI*2/sides;Point3d bp=new Point3d(Math.cos(a)*base/2,-hh,Math.sin(a)*base/2);rotatePoint(sd,bp);vs[2+i]=new Point3d(cx+bp.x,cy+bp.y,cz+bp.z);}
        List<int[]> fs=new ArrayList<>();
        for(int i=0;i<sides;i++){int n=(i+1)%sides;fs.add(new int[]{0,2+i,2+n});fs.add(new int[]{1,2+n,2+i});}
        return new MeshResult(vs,fs.toArray(new int[0][]));
    }

    private static MeshResult computeIcosahedron(ShapeData sd, double cx, double cy, double cz) {
        double phi=(1+Math.sqrt(5))/2;
        Point3d[] lc={new Point3d(-1,phi,0),new Point3d(1,phi,0),new Point3d(-1,-phi,0),new Point3d(1,-phi,0),new Point3d(0,-1,phi),new Point3d(0,1,phi),new Point3d(0,-1,-phi),new Point3d(0,1,-phi),new Point3d(phi,0,-1),new Point3d(phi,0,1),new Point3d(-phi,0,-1),new Point3d(-phi,0,1)};
        Point3d[] vs=new Point3d[12];
        for(int i=0;i<12;i++){double len=Math.sqrt(lc[i].x*lc[i].x+lc[i].y*lc[i].y+lc[i].z*lc[i].z);Point3d pt=new Point3d(lc[i].x/len,lc[i].y/len,lc[i].z/len);rotatePoint(sd,pt);vs[i]=new Point3d(cx+pt.x,cy+pt.y,cz+pt.z);}
        int[][] tri={{0,11,5},{0,5,1},{0,1,7},{0,7,10},{0,10,11},{1,5,9},{5,11,4},{11,10,2},{10,7,6},{7,1,8},{3,9,4},{3,4,2},{3,2,6},{3,6,8},{3,8,9},{4,9,5},{2,4,11},{6,2,10},{8,6,7},{9,8,1}};
        return new MeshResult(vs,tri);
    }

    private static MeshResult computeRing(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.ringSegs,8),tSegs=Math.max(sd.ringTubeSegs,4);double R=Math.max(sd.ringMajorR,1.0),r=Math.max(sd.ringMinorR,0.2);
        Point3d[] vs=new Point3d[segs*tSegs];List<int[]> fs=new ArrayList<>();
        for(int si=0;si<segs;si++){double th=si*Math.PI*2/segs;double rx=Math.cos(th)*R,rz=Math.sin(th)*R,nx=Math.cos(th),nz=Math.sin(th);
        for(int ti=0;ti<tSegs;ti++){double phi=ti*Math.PI*2/tSegs;double vy=Math.sin(phi)*r,vr=Math.cos(phi)*r;Point3d pt=new Point3d(rx+nx*vr,vy,rz+nz*vr);rotatePoint(sd,pt);vs[si*tSegs+ti]=new Point3d(cx+pt.x,cy+pt.y,cz+pt.z);}}
        for(int si=0;si<segs;si++){int ns=(si+1)%segs;for(int ti=0;ti<tSegs;ti++){int nt=(ti+1)%tSegs;int a=si*tSegs+ti,b=ns*tSegs+ti,c=si*tSegs+nt,d=ns*tSegs+nt;fs.add(new int[]{a,b,d,c});}}
        return new MeshResult(vs,fs.toArray(new int[0][]));
    }

    private static MeshResult computeCone(ShapeData sd, double cx, double cy, double cz) {
        int segs=Math.max(sd.segments,8);double topR=Math.max(sd.coneTopR,0.0),botR=Math.max(sd.coneBottomR,0.5),h=Math.max(sd.height,1.0),hh=h/2;
        List<Point3d> vl=new ArrayList<>();List<int[]> fs=new ArrayList<>();
        Point3d tc=new Point3d(0,hh,0);rotatePoint(sd,tc);vl.add(new Point3d(cx+tc.x,cy+tc.y,cz+tc.z));
        Point3d bc=new Point3d(0,-hh,0);rotatePoint(sd,bc);vl.add(new Point3d(cx+bc.x,cy+bc.y,cz+bc.z));
        int topS=vl.size(); if(topR>0.001){for(int i=0;i<segs;i++){double a=i*Math.PI*2/segs;Point3d v=new Point3d(Math.cos(a)*topR,hh,Math.sin(a)*topR);rotatePoint(sd,v);vl.add(new Point3d(cx+v.x,cy+v.y,cz+v.z));}}else topS=0;
        int botS=vl.size(); for(int i=0;i<segs;i++){double a=i*Math.PI*2/segs;Point3d v=new Point3d(Math.cos(a)*botR,-hh,Math.sin(a)*botR);rotatePoint(sd,v);vl.add(new Point3d(cx+v.x,cy+v.y,cz+v.z));}
        if(topR>0.001){for(int i=0;i<segs;i++){int n=(i+1)%segs;fs.add(new int[]{0,topS+i,topS+n});}}else{for(int i=0;i<segs;i++){int n=(i+1)%segs;fs.add(new int[]{0,botS+i,botS+n});}}
        for(int i=0;i<segs;i++){int n=(i+1)%segs;fs.add(new int[]{1,botS+n,botS+i});}
        if(topR>0.001){for(int i=0;i<segs;i++){int n=(i+1)%segs;int t1=topS+i,t2=topS+n,b1=botS+i,b2=botS+n;fs.add(new int[]{t1,t2,b2,b1});}}
        return new MeshResult(vl.toArray(new Point3d[0]),fs.toArray(new int[0][]));
    }

}
